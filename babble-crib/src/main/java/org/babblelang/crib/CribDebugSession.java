package org.babblelang.crib;

import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.Bootstrap;
import com.sun.jdi.Location;
import com.sun.jdi.Method;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.VMDisconnectedException;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.connect.IllegalConnectorArgumentsException;
import com.sun.jdi.connect.ListeningConnector;
import com.sun.jdi.event.BreakpointEvent;
import com.sun.jdi.event.ClassPrepareEvent;
import com.sun.jdi.event.Event;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.event.VMDeathEvent;
import com.sun.jdi.event.VMDisconnectEvent;
import com.sun.jdi.request.BreakpointRequest;
import com.sun.jdi.request.ClassPrepareRequest;
import com.sun.jdi.request.EventRequest;
import com.sun.jdi.request.EventRequestManager;
import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The coordinator's JDI session with one worker JVM, observing coverage probes through the worker's
 * JDWP agent ({@code BIP041-D9}–{@code D11}, {@code BIP041-D18}).
 *
 * <p>The worker's agent connects out to a single-use loopback listener ({@link #listen()}). Probes
 * are armed one window at a time while the worker waits for its next frame, as non-suspending
 * breakpoints: count-filtered to one report for lines and methods, unfiltered for branch sites and
 * arm entries, whose order names the arm taken (§9.6). A non-suspending breakpoint on {@link
 * CribEvaluator#probeWindowClose()} marks each window's end. No worker thread ever waits for this
 * session: a failure here only sets {@link ProbeRun#failure()}.
 */
final class CribDebugSession implements Closeable {

    /** Longest wait for a window's close event after its result frame ({@code BIP041-D18}). */
    static final long CLOSE_WAIT_MS = 1_000L;

    /** Most breakpoint requests one window may arm. */
    static final int MAX_REQUESTS_PER_WINDOW = 1_024;

    private static final String HANDLER = "crib.handler";
    private static final String CLOSE_METHOD = "probeWindowClose";
    private static final ReentrantLock LISTEN_LOCK = new ReentrantLock();

    private static volatile Boolean available;

    /** Whether this JVM can drive a debugger: {@code jdk.jdi} is resolved. */
    static boolean isAvailable() {
        Boolean cached = available;
        if (cached == null) {
            boolean ok;
            try {
                Class.forName(
                        "com.sun.jdi.Bootstrap", false, CribDebugSession.class.getClassLoader());
                ok = true;
            } catch (ClassNotFoundException | LinkageError e) {
                ok = false;
            }
            available = cached = ok;
        }
        return cached;
    }

    // ------------------------------------------------------------------ Connection

    /** A single-use listener a worker's JDWP agent connects to ({@code BIP041-D10}). */
    static final class Listener implements Closeable {
        private final ListeningConnector connector;
        private final Map<String, Connector.Argument> args;
        private final int port;
        private boolean listening = true;

        private Listener(
                ListeningConnector connector, Map<String, Connector.Argument> args, int port) {
            this.connector = connector;
            this.args = args;
            this.port = port;
        }

        /** The {@code -agentlib:jdwp} option that makes a worker connect to this listener. */
        String agentOption() {
            return "-agentlib:jdwp=transport=dt_socket,server=n,suspend=n,address=127.0.0.1:"
                    + port;
        }

        /** Accepts the worker's connection, then stops listening. */
        CribDebugSession accept(long timeoutMs) throws IOException {
            try {
                args.get("timeout").setValue(String.valueOf(Math.max(1L, timeoutMs)));
                VirtualMachine vm = connector.accept(args);
                return new CribDebugSession(vm);
            } catch (IllegalConnectorArgumentsException e) {
                throw new IOException("Cannot accept the worker's debugger connection: " + e, e);
            } finally {
                close();
            }
        }

        @Override
        public void close() {
            if (listening) {
                listening = false;
                try {
                    connector.stopListening(args);
                } catch (IOException | IllegalConnectorArgumentsException ignored) {
                    // Already stopped.
                } finally {
                    LISTEN_LOCK.unlock();
                }
            }
        }
    }

    /**
     * Opens a loopback listener on an ephemeral port. JDI's listening connector keys listeners by
     * their arguments, so listeners are opened one at a time: the lock is held until {@link
     * Listener#accept} or {@link Listener#close} stops listening.
     */
    static Listener listen() throws IOException {
        ListeningConnector connector = null;
        for (ListeningConnector c : Bootstrap.virtualMachineManager().listeningConnectors()) {
            if ("com.sun.jdi.SocketListen".equals(c.name())) {
                connector = c;
            }
        }
        if (connector == null) {
            throw new IOException("No com.sun.jdi.SocketListen connector");
        }
        Map<String, Connector.Argument> args = connector.defaultArguments();
        args.get("port").setValue("0");
        if (args.containsKey("localAddress")) {
            args.get("localAddress").setValue("127.0.0.1");
        }
        LISTEN_LOCK.lock();
        try {
            String address = connector.startListening(args);
            int port = Integer.parseInt(address.substring(address.lastIndexOf(':') + 1));
            return new Listener(connector, args, port);
        } catch (IOException | IllegalConnectorArgumentsException | RuntimeException e) {
            LISTEN_LOCK.unlock();
            throw new IOException("Cannot open the debugger listener: " + e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------ Results

    /** Where a probe was reached: case index to mode labels. */
    static Map<Integer, Set<String>> newReach() {
        return new TreeMap<>();
    }

    /** One branch arm of a {@code :br} probe. */
    record Arm(
            String name,
            long site,
            long bci,
            Map<Integer, Set<String>> reachedIn,
            Map<Integer, Set<String>> exhaustedIn) {}

    /**
     * What a trial's probes observed: per probe, where it was reached (lines and methods) or its
     * arms (branches); {@code failure} is set when probing was cut short.
     */
    record ProbeRun(
            List<Map<Integer, Set<String>>> reachedIn, List<List<Arm>> arms, String failure) {}

    // ------------------------------------------------------------------ Session state

    private final VirtualMachine vm;
    private final EventRequestManager erm;
    private final Thread eventLoop;
    private final CountDownLatch disconnected = new CountDownLatch(1);
    private final Map<String, Resolution> resolutions = new HashMap<>();

    private BreakpointRequest closeRequest;

    // Line and method requests stay armed across trials, keyed by probe location: most of them
    // never fire, and re-creating one costs the worker a safepoint. Branch sites, which report
    // every execution, are deleted at the end of each trial.
    private final Map<String, List<LineUnit>> cachedLines = new HashMap<>();

    private volatile CountDownLatch barrier;

    // Trial state, written by the coordinator thread between windows and by the event loop during
    // one; windows are sequential and the close latch orders the two.
    private volatile TrialState trial;

    private CribDebugSession(VirtualMachine vm) {
        this.vm = vm;
        this.erm = vm.eventRequestManager();
        this.eventLoop = new Thread(this::runEventLoop, "crib-worker-jdwp");
        this.eventLoop.setDaemon(true);
        this.eventLoop.start();
    }

    boolean isConnected() {
        return disconnected.getCount() > 0;
    }

    /** Waits until the worker's events are drained, after its process was killed. */
    void awaitDisconnect(long timeoutMs) {
        try {
            disconnected.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        try {
            vm.dispose();
        } catch (VMDisconnectedException ignored) {
            // Already gone.
        }
        disconnected.countDown();
    }

    // ------------------------------------------------------------------ Trial lifecycle

    /** Window labels, in order: case index and mode label. */
    record WindowKey(int caseIndex, String mode) {}

    /**
     * Expects a close-marker event outside any window: the worker hits the marker once more after a
     * {@code begin} frame, so {@link #beginTrial} knows every earlier event has been handled.
     */
    void startBarrier() {
        try {
            if (closeRequest == null) {
                // Stays enabled for the session: only probed trials call the close marker.
                closeRequest = createCloseRequest();
                closeRequest.enable();
            }
            barrier = new CountDownLatch(1);
        } catch (RuntimeException e) {
            barrier = null;
        }
    }

    /**
     * Starts observing a trial whose probed classes the worker has already loaded. Resolves each
     * probe to bytecode locations of the classes the worker actually runs; breakpoints are created
     * as windows are armed.
     */
    void beginTrial(
            List<CribProbeResolver.ResolvedProbe> probes,
            List<WindowKey> windows,
            int eventBudget) {
        beginObservation(probes, new ArrayList<>(windows), eventBudget, false);
    }

    /**
     * Starts a baseline pass over suite files ({@code BIP041-I6}): line/method probes stay expired
     * once hit, branch sites accumulate seen arms across files (resetting only per-file event
     * budgets), and {@link #allBaselineTargetsReached()} enables early exit.
     */
    void beginBaseline(List<CribProbeResolver.ResolvedProbe> probes, int eventBudget) {
        beginObservation(probes, new ArrayList<>(), eventBudget, true);
    }

    private void beginObservation(
            List<CribProbeResolver.ResolvedProbe> probes,
            List<WindowKey> windows,
            int eventBudget,
            boolean baseline) {
        TrialState state = new TrialState(probes, windows, eventBudget, baseline);
        try {
            if (closeRequest == null) {
                closeRequest = createCloseRequest();
                closeRequest.enable();
            }
            // The worker's begun reply can overtake its marker event: the two channels are not
            // ordered, so the barrier stays installed until its event has been handled.
            CountDownLatch b = barrier;
            boolean passed = b != null && b.await(CLOSE_WAIT_MS, TimeUnit.MILLISECONDS);
            barrier = null;
            if (!passed) {
                state.fail("the worker's begin marker didn't arrive");
            }
            Set<String> requested = new java.util.HashSet<>();
            for (CribProbeResolver.ResolvedProbe probe : probes) {
                requested.add(probe.location());
            }
            List<EventRequest> stale = new ArrayList<>();
            cachedLines
                    .entrySet()
                    .removeIf(e -> {
                        if (requested.contains(e.getKey())) {
                            return false;
                        }
                        for (LineUnit unit : e.getValue()) {
                            if (unit.request != null && !unit.fired) {
                                stale.add(unit.request);
                            }
                        }
                        return true;
                    });
            deleteAll(stale);
            int units = 0;
            for (int p = 0; p < probes.size(); p++) {
                CribProbeResolver.ResolvedProbe probe = probes.get(p);
                if (probe.dynamic()) {
                    state.arms.add(new ArrayList<>());
                    for (String cls : probe.classes()) {
                        state.dynamicWatchers.computeIfAbsent(cls, k -> new ArrayList<>()).add(p);
                    }
                    continue;
                }
                Resolution r =
                        resolutions.computeIfAbsent(probe.location(), k -> resolveProbe(probe));
                List<Arm> arms = new ArrayList<>();
                if (r.failure != null) {
                    state.fail(r.failure);
                } else if (r.sites == null) {
                    List<LineUnit> cached =
                            cachedLines.computeIfAbsent(
                                    probe.location(),
                                    k -> {
                                        List<LineUnit> list = new ArrayList<>();
                                        for (Location loc : r.locations) {
                                            list.add(new LineUnit(loc));
                                        }
                                        return list;
                                    });
                    for (LineUnit unit : cached) {
                        unit.probe = p;
                        state.lines.add(unit);
                        units++;
                    }
                } else {
                    for (Site site : r.sites) {
                        state.sites.add(new SiteState(p, arms.size(), site));
                        for (int a = 0; a < site.armNames.size(); a++) {
                            arms.add(
                                    new Arm(
                                            site.armNames.get(a),
                                            site.bci,
                                            site.armTargets.get(a),
                                            newReach(),
                                            newReach()));
                        }
                        units += 1 + site.armLocations.size();
                    }
                }
                state.arms.add(arms);
            }
            if (units > MAX_REQUESTS_PER_WINDOW) {
                state.fail(
                        "probes need "
                                + units
                                + " breakpoints, more than "
                                + MAX_REQUESTS_PER_WINDOW);
            } else if (!state.dynamicWatchers.isEmpty() && state.failure == null) {
                for (String cls : state.dynamicWatchers.keySet()) {
                    ClassPrepareRequest cpr = erm.createClassPrepareRequest();
                    cpr.addClassFilter(cls);
                    cpr.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
                    cpr.enable();
                    state.classPrepareRequests.add(cpr);
                }
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            state.fail("interrupted while arming the trial");
        } catch (RuntimeException e) {
            state.fail("Debugger error while arming the trial: " + e);
        }
        trial = state;
    }

    /**
     * Arms window {@code w}'s probes. The worker must be idle, waiting for its next frame. Requests
     * that haven't fired yet carry over from the previous window: only those that fired, or whose
     * branch site completed, are created again, since setting a breakpoint costs the worker a
     * safepoint.
     */
    void armWindow(int w) {
        TrialState state = trial;
        if (state == null || state.failure != null) {
            return;
        }
        List<EventRequest> created = new ArrayList<>();
        try {
            state.pending.clear();
            for (LineUnit unit : state.lines) {
                if (unit.request == null || unit.fired) {
                    // A fired request has expired in the worker (count filter 1): replace it.
                    BreakpointRequest req = erm.createBreakpointRequest(unit.location);
                    req.setSuspendPolicy(EventRequest.SUSPEND_NONE);
                    req.addCountFilter(1);
                    req.putProperty(HANDLER, unit);
                    unit.request = req;
                    unit.fired = false;
                    created.add(req);
                }
            }
            for (SiteState site : state.sites) {
                site.resetWindow();
                if (site.requests.isEmpty() || site.deleted) {
                    site.requests.clear();
                    site.deleted = false;
                    BreakpointRequest at = erm.createBreakpointRequest(site.site.location);
                    at.setSuspendPolicy(EventRequest.SUSPEND_NONE);
                    at.putProperty(HANDLER, new SiteHit(site));
                    site.requests.add(at);
                    for (int a = 0; a < site.site.armLocations.size(); a++) {
                        BreakpointRequest entry =
                                erm.createBreakpointRequest(site.site.armLocations.get(a));
                        entry.setSuspendPolicy(EventRequest.SUSPEND_NONE);
                        entry.putProperty(HANDLER, new ArmHit(site, a));
                        site.requests.add(entry);
                    }
                    created.addAll(site.requests);
                }
            }
            state.current = w;
            for (EventRequest req : created) {
                req.enable();
            }
        } catch (RuntimeException e) {
            state.current = -1;
            deleteAll(created);
            state.fail("Debugger error while arming window " + w + ": " + e.getMessage());
        }
    }

    /**
     * Arms one baseline file window ({@code BIP041-I6}): skips line/method probes already hit and
     * branch sites whose arms have all been seen, keeping still-open branch sites armed across
     * files while resetting their per-file event budget.
     */
    void armBaselineWindow(int fileIndex, String modeLabel) {
        TrialState state = trial;
        if (state == null || state.failure != null) {
            return;
        }
        List<EventRequest> created = new ArrayList<>();
        try {
            state.pending.clear();
            while (state.windows.size() <= fileIndex) {
                state.windows.add(new WindowKey(state.windows.size() + 1, modeLabel));
            }
            for (LineUnit unit : state.lines) {
                if (!state.reachedIn.get(unit.probe).isEmpty()) {
                    continue;
                }
                if (unit.request == null || unit.fired) {
                    BreakpointRequest req = erm.createBreakpointRequest(unit.location);
                    req.setSuspendPolicy(EventRequest.SUSPEND_NONE);
                    req.addCountFilter(1);
                    req.putProperty(HANDLER, unit);
                    unit.request = req;
                    unit.fired = false;
                    created.add(req);
                }
            }
            for (SiteState site : state.sites) {
                if (site.allSeen()) {
                    continue;
                }
                site.resetBudget();
                if (site.requests.isEmpty() || site.deleted) {
                    site.requests.clear();
                    site.deleted = false;
                    BreakpointRequest at = erm.createBreakpointRequest(site.site.location);
                    at.setSuspendPolicy(EventRequest.SUSPEND_NONE);
                    at.putProperty(HANDLER, new SiteHit(site));
                    site.requests.add(at);
                    for (int a = 0; a < site.site.armLocations.size(); a++) {
                        BreakpointRequest entry =
                                erm.createBreakpointRequest(site.site.armLocations.get(a));
                        entry.setSuspendPolicy(EventRequest.SUSPEND_NONE);
                        entry.putProperty(HANDLER, new ArmHit(site, a));
                        site.requests.add(entry);
                    }
                    created.addAll(site.requests);
                }
            }
            state.current = fileIndex;
            for (EventRequest req : created) {
                req.enable();
            }
        } catch (RuntimeException e) {
            state.current = -1;
            deleteAll(created);
            state.fail(
                    "Debugger error while arming baseline file "
                            + fileIndex
                            + ": "
                            + e.getMessage());
        }
    }

    /**
     * Whether every probe and every branch arm in the active baseline run has already been reached,
     * allowing the remaining baseline files to be skipped ({@code BIP041-I6}).
     */
    boolean allBaselineTargetsReached() {
        TrialState state = trial;
        if (state == null || state.failure != null || state.probes.isEmpty()) {
            return false;
        }
        for (int p = 0; p < state.probes.size(); p++) {
            CribProbeResolver.ResolvedProbe probe = state.probes.get(p);
            if (probe.spec().kind() != CribProbeSpec.Kind.BRANCH) {
                if (state.reachedIn.get(p).isEmpty()) {
                    return false;
                }
                continue;
            }
            if (probe.dynamic()) {
                synchronized (state) {
                    if (!state.preparedDynamicClasses.containsAll(probe.classes())) {
                        return false;
                    }
                    List<Arm> dynArms = state.arms.get(p);
                    if (dynArms.isEmpty()) {
                        return false;
                    }
                    for (Arm arm : dynArms) {
                        if (arm.reachedIn().isEmpty()) {
                            return false;
                        }
                    }
                }
                continue;
            }
            boolean hasSite = false;
            for (SiteState site : state.sites) {
                if (site.probe == p) {
                    hasSite = true;
                    if (!site.allSeen()) {
                        return false;
                    }
                }
            }
            if (!hasSite) {
                return false;
            }
        }
        return true;
    }

    /**
     * Ends window {@code w}: waits for its close event, at most {@link #CLOSE_WAIT_MS}. Every hit
     * of the window was queued before it.
     */
    void closeWindow(int w) {
        TrialState state = trial;
        if (state == null || state.current != w) {
            return;
        }
        boolean closed;
        try {
            closed = state.closeLatch(w).await(CLOSE_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            closed = false;
        }
        state.current = -1;
        deleteWindowDynamic(state);
        if (!closed) {
            state.fail(
                    isConnected()
                            ? "window " + w + " closed without its close event"
                            : "worker JVM disconnected");
            deleteRemaining(state);
        }
    }

    /** Stops probing the rest of the trial, keeping what was recorded. */
    void abandon(String reason) {
        TrialState state = trial;
        if (state != null) {
            state.fail(reason);
            state.current = -1;
            deleteRemaining(state);
        }
    }

    /** Ends the trial and returns what its probes observed. */
    ProbeRun endTrial() {
        TrialState state = trial;
        trial = null;
        if (state == null) {
            return new ProbeRun(List.of(), List.of(), "no trial");
        }
        deleteWindowDynamic(state);
        deleteDynamicWatchers(state);
        deleteSites(state);
        if (state.failure != null) {
            deleteRemaining(state);
        }
        return new ProbeRun(state.reachedIn, state.arms, state.failure);
    }

    /**
     * Deletes the trial's live requests and forgets its cached line requests; fired line requests
     * already expired in the worker.
     */
    private void deleteRemaining(TrialState state) {
        deleteWindowDynamic(state);
        deleteDynamicWatchers(state);
        List<EventRequest> live = new ArrayList<>();
        for (LineUnit unit : state.lines) {
            if (unit.request != null && !unit.fired) {
                live.add(unit.request);
            }
            unit.request = null;
        }
        cachedLines.clear();
        deleteAll(live);
        deleteSites(state);
    }

    private void deleteWindowDynamic(TrialState state) {
        List<EventRequest> live = new ArrayList<>();
        synchronized (state) {
            for (LineUnit unit : state.windowDynamicLines) {
                if (unit.request != null && !unit.fired) {
                    live.add(unit.request);
                }
                unit.request = null;
            }
            state.windowDynamicLines.clear();
            for (SiteState site : state.windowDynamicSites) {
                if (!site.deleted) {
                    site.deleted = true;
                    live.addAll(site.requests);
                }
            }
            state.windowDynamicSites.clear();
        }
        deleteAll(live);
    }

    private void deleteDynamicWatchers(TrialState state) {
        List<EventRequest> live;
        synchronized (state) {
            live = new ArrayList<>(state.classPrepareRequests);
            state.classPrepareRequests.clear();
        }
        deleteAll(live);
    }

    private void deleteSites(TrialState state) {
        List<EventRequest> live = new ArrayList<>();
        for (SiteState site : state.sites) {
            if (!site.deleted) {
                site.deleted = true;
                live.addAll(site.requests);
            }
        }
        deleteAll(live);
    }

    private void deleteSite(SiteState site) {
        if (!site.deleted) {
            site.deleted = true;
            deleteAll(site.requests);
        }
    }

    private void deleteAll(List<? extends EventRequest> requests) {
        if (!isConnected() || requests.isEmpty()) {
            return;
        }
        try {
            erm.deleteEventRequests(requests);
        } catch (RuntimeException ignored) {
            // The worker is gone.
        }
    }

    // ------------------------------------------------------------------ Event loop

    private void runEventLoop() {
        try {
            while (true) {
                EventSet set = vm.eventQueue().remove();
                boolean last = false;
                List<BreakpointEvent> breakpoints = new ArrayList<>();
                List<ClassPrepareEvent> classPrepares = null;
                for (Event event : set) {
                    if (event instanceof BreakpointEvent be) {
                        breakpoints.add(be);
                    } else if (event instanceof ClassPrepareEvent cpe) {
                        if (classPrepares == null) {
                            classPrepares = new ArrayList<>(2);
                        }
                        classPrepares.add(cpe);
                    } else if (event instanceof VMDisconnectEvent
                            || event instanceof VMDeathEvent) {
                        last = event instanceof VMDisconnectEvent;
                    }
                }
                if (classPrepares != null) {
                    handleClassPrepares(classPrepares);
                }
                if (!breakpoints.isEmpty()) {
                    handle(breakpoints);
                }
                if (set.suspendPolicy() != EventRequest.SUSPEND_NONE) {
                    set.resume();
                }
                if (last) {
                    break;
                }
            }
        } catch (InterruptedException | VMDisconnectedException e) {
            // Disconnected.
        } finally {
            disconnected.countDown();
            TrialState state = trial;
            if (state != null) {
                state.releaseAllLatches();
            }
        }
    }

    /**
     * Handles the breakpoint events of one event set, all on one thread at one location. A branch
     * site's arm is the location of the next event on the same thread (§9.6), so arm entries are
     * matched against the thread's pending sites before new sites become pending.
     */
    private void handle(List<BreakpointEvent> events) {
        boolean closeEvent = false;
        for (BreakpointEvent be : events) {
            if (be.request().getProperty(HANDLER) instanceof LineUnit unit) {
                // Expired in the worker (count filter 1), in a window or not.
                unit.fired = true;
            } else if (be.request() == closeRequest) {
                closeEvent = true;
            }
        }
        TrialState state = trial;
        if (state == null || state.current < 0) {
            CountDownLatch b = barrier;
            if (closeEvent && b != null) {
                b.countDown();
            }
            return;
        }
        ThreadReference thread = events.get(0).thread();
        List<SiteState> pending = state.pending.remove(thread);
        List<SiteState> newlyPending = null;
        boolean close = false;
        for (BreakpointEvent be : events) {
            Object handler = be.request().getProperty(HANDLER);
            if (handler instanceof ArmHit ah && pending != null && pending.contains(ah.site)) {
                state.recordArm(ah.site, ah.arm);
            }
        }
        for (BreakpointEvent be : events) {
            Object handler = be.request().getProperty(HANDLER);
            if (handler == null && be.request() == closeRequest) {
                close = true;
            } else if (handler instanceof LineUnit unit) {
                state.recordLine(unit.probe);
            } else if (handler instanceof SiteHit sh) {
                if (state.countSiteEvent(sh.site)) {
                    if (newlyPending == null) {
                        newlyPending = new ArrayList<>(2);
                    }
                    newlyPending.add(sh.site);
                } else {
                    deleteSite(sh.site);
                }
            } else if (handler instanceof ArmHit ah && !state.countSiteEvent(ah.site)) {
                deleteSite(ah.site);
            }
        }
        if (newlyPending != null) {
            state.pending.put(thread, newlyPending);
        }
        if (close) {
            state.closeLatch(state.current).countDown();
        }
    }

    /**
     * Arms breakpoints on dynamically prepared runtime classes (such as {@code babble.std.*}
     * compiled into per-window {@code ScriptClassLoader}s) while the preparing thread is suspended.
     */
    private void handleClassPrepares(List<ClassPrepareEvent> events) {
        TrialState state = trial;
        if (state == null || state.current < 0 || state.failure != null) {
            return;
        }
        int w = state.current;
        String mode = state.windows.get(w).mode();
        for (ClassPrepareEvent cpe : events) {
            ReferenceType type = cpe.referenceType();
            List<Integer> watchers = state.dynamicWatchers.get(type.name());
            if (watchers == null || watchers.isEmpty()) {
                continue;
            }
            synchronized (state) {
                state.preparedDynamicClasses.add(type.name());
            }
            for (int p : watchers) {
                CribProbeResolver.ResolvedProbe probe = state.probes.get(p);
                CribProbeSpec spec = probe.spec();
                try {
                    if (spec.kind() == CribProbeSpec.Kind.BRANCH) {
                        if (!shouldArmDynamicBranch(state, probe, mode)) {
                            continue;
                        }
                        armDynamicBranch(state, p, type, spec.line());
                    } else {
                        if (state.baseline && !state.reachedIn.get(p).isEmpty()) {
                            continue;
                        }
                        armDynamicLineOrMethod(state, p, type, spec);
                    }
                } catch (RuntimeException e) {
                    state.fail(
                            "Debugger error while arming dynamic probe "
                                    + probe.location()
                                    + ": "
                                    + e);
                }
            }
        }
    }

    private boolean shouldArmDynamicBranch(
            TrialState state, CribProbeResolver.ResolvedProbe probe, String mode) {
        if (probe.scope().credits(mode)) {
            return true;
        }
        if ("interpret".equals(mode)) {
            return false;
        }
        for (WindowKey wk : state.windows) {
            if (probe.scope().credits(wk.mode())) {
                return false;
            }
        }
        return true;
    }

    private void armDynamicLineOrMethod(
            TrialState state, int probeIndex, ReferenceType type, CribProbeSpec spec) {
        List<Location> locations = new ArrayList<>();
        if (spec.kind() == CribProbeSpec.Kind.METHOD) {
            for (Method m : type.methodsByName(spec.method())) {
                if ((spec.descriptor() == null || m.signature().equals(spec.descriptor()))
                        && !m.isAbstract()
                        && !m.isNative()
                        && m.location() != null) {
                    locations.add(m.location());
                }
            }
        } else {
            for (Method m : type.methods()) {
                locations.addAll(lineLocations(m, spec.line()));
            }
        }
        synchronized (state) {
            if (state.current < 0) {
                return;
            }
            for (Location loc : locations) {
                LineUnit unit = new LineUnit(loc);
                unit.probe = probeIndex;
                BreakpointRequest req = erm.createBreakpointRequest(loc);
                req.setSuspendPolicy(EventRequest.SUSPEND_NONE);
                req.addCountFilter(1);
                req.putProperty(HANDLER, unit);
                unit.request = req;
                state.windowDynamicLines.add(unit);
                req.enable();
            }
        }
    }

    private void armDynamicBranch(TrialState state, int probeIndex, ReferenceType type, int line) {
        synchronized (state) {
            if (state.current < 0) {
                return;
            }
            List<Arm> probeArms = state.arms.get(probeIndex);
            for (Method m : type.methods()) {
                List<Site> sites = branchSites(m, line);
                for (Site site : sites) {
                    String key =
                            probeIndex
                                    + "|"
                                    + type.name()
                                    + "|"
                                    + m.name()
                                    + m.signature()
                                    + "|"
                                    + site.bci;
                    Integer armBase = state.dynamicSiteArmBase.get(key);
                    if (armBase == null) {
                        armBase = probeArms.size();
                        state.dynamicSiteArmBase.put(key, armBase);
                        for (int a = 0; a < site.armNames.size(); a++) {
                            probeArms.add(
                                    new Arm(
                                            site.armNames.get(a),
                                            site.bci,
                                            site.armTargets.get(a),
                                            newReach(),
                                            newReach()));
                        }
                    }
                    SiteState ss = new SiteState(probeIndex, armBase, site);
                    if (state.baseline) {
                        for (int a = 0; a < site.armNames.size(); a++) {
                            if (!probeArms.get(armBase + a).reachedIn().isEmpty()) {
                                ss.seen[a] = true;
                            }
                        }
                        if (ss.allSeen()) {
                            continue;
                        }
                    }
                    BreakpointRequest at = erm.createBreakpointRequest(site.location);
                    at.setSuspendPolicy(EventRequest.SUSPEND_NONE);
                    at.putProperty(HANDLER, new SiteHit(ss));
                    ss.requests.add(at);
                    for (int a = 0; a < site.armLocations.size(); a++) {
                        BreakpointRequest entry =
                                erm.createBreakpointRequest(site.armLocations.get(a));
                        entry.setSuspendPolicy(EventRequest.SUSPEND_NONE);
                        entry.putProperty(HANDLER, new ArmHit(ss, a));
                        ss.requests.add(entry);
                    }
                    state.windowDynamicSites.add(ss);
                    for (BreakpointRequest req : ss.requests) {
                        req.enable();
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ Probe resolution

    /** One bytecode location of a line or method probe, and its current request. */
    private static final class LineUnit {
        final Location location;
        volatile int probe;
        BreakpointRequest request;
        volatile boolean fired;

        LineUnit(Location location) {
            this.location = location;
        }
    }

    private record SiteHit(SiteState site) {}

    private record ArmHit(SiteState site, int arm) {}

    /** A branch instruction and its arms: names, targets and entry locations. */
    private record Site(
            Location location,
            long bci,
            List<String> armNames,
            List<Long> armTargets,
            List<Location> armLocations) {}

    /** A probe's bytecode locations (lines, methods) or branch sites, or why it has none. */
    private record Resolution(List<Location> locations, List<Site> sites, String failure) {}

    private BreakpointRequest createCloseRequest() {
        List<ReferenceType> types = vm.classesByName(CribEvaluator.class.getName());
        for (ReferenceType type : types) {
            for (Method m : type.methodsByName(CLOSE_METHOD)) {
                if (m.location() != null) {
                    BreakpointRequest req = erm.createBreakpointRequest(m.location());
                    req.setSuspendPolicy(EventRequest.SUSPEND_NONE);
                    return req;
                }
            }
        }
        throw new IllegalStateException("CribEvaluator." + CLOSE_METHOD + " is not loaded");
    }

    private Resolution resolveProbe(CribProbeResolver.ResolvedProbe probe) {
        try {
            List<ReferenceType> types = new ArrayList<>();
            for (String cls : probe.classes()) {
                for (ReferenceType t : vm.classesByName(cls)) {
                    if (t.isPrepared()) {
                        types.add(t);
                    }
                }
            }
            if (types.isEmpty()) {
                return new Resolution(
                        null,
                        null,
                        "class " + probe.classes().get(0) + " is not loaded in the worker");
            }
            CribProbeSpec spec = probe.spec();
            switch (spec.kind()) {
                case METHOD -> {
                    List<Location> locations = new ArrayList<>();
                    for (ReferenceType t : types) {
                        for (Method m : t.methodsByName(spec.method())) {
                            if ((spec.descriptor() == null
                                            || m.signature().equals(spec.descriptor()))
                                    && !m.isAbstract()
                                    && !m.isNative()
                                    && m.location() != null) {
                                locations.add(m.location());
                            }
                        }
                    }
                    return locations.isEmpty()
                            ? new Resolution(null, null, "no code for " + spec.text())
                            : new Resolution(locations, null, null);
                }
                case LINE -> {
                    List<Location> locations = new ArrayList<>();
                    for (ReferenceType t : types) {
                        for (Method m : t.methods()) {
                            locations.addAll(lineLocations(m, spec.line()));
                        }
                    }
                    return locations.isEmpty()
                            ? new Resolution(null, null, "no code at line " + spec.line())
                            : new Resolution(locations, null, null);
                }
                default -> {
                    List<Site> sites = new ArrayList<>();
                    for (ReferenceType t : types) {
                        for (Method m : t.methods()) {
                            sites.addAll(branchSites(m, spec.line()));
                        }
                    }
                    return sites.isEmpty()
                            ? new Resolution(null, null, "no branch at line " + spec.line())
                            : new Resolution(null, sites, null);
                }
            }
        } catch (RuntimeException e) {
            return new Resolution(null, null, "cannot resolve " + probe.location() + ": " + e);
        }
    }

    /** A method's code, indexed by line. */
    private record Code(byte[] bytes, long[] starts, int[] lines, Set<Long> entryStarts) {

        int lineAt(long pc) {
            int line = -1;
            for (int i = 0; i < starts.length && starts[i] <= pc; i++) {
                line = lines[i];
            }
            return line;
        }
    }

    private static Code code(Method m) {
        if (m.isAbstract() || m.isNative()) {
            return null;
        }
        List<Location> table;
        try {
            table = new ArrayList<>(m.allLineLocations());
        } catch (AbsentInformationException e) {
            return null;
        }
        if (table.isEmpty()) {
            return null;
        }
        table.sort((a, b) -> Long.compare(a.codeIndex(), b.codeIndex()));
        long[] starts = new long[table.size()];
        int[] lines = new int[table.size()];
        Set<Long> entryStarts = new TreeSet<>();
        for (int i = 0; i < table.size(); i++) {
            starts[i] = table.get(i).codeIndex();
            lines[i] = table.get(i).lineNumber();
            entryStarts.add(starts[i]);
        }
        return new Code(m.bytecodes(), starts, lines, entryStarts);
    }

    /**
     * The locations of {@code line} in {@code m}: the start of each of its line-number entries, and
     * every jump target inside the line that code of another line can reach.
     */
    private static List<Location> lineLocations(Method m, int line) {
        Code code = code(m);
        if (code == null) {
            return List.of();
        }
        Set<Long> pcs = new TreeSet<>();
        for (int i = 0; i < code.starts.length; i++) {
            if (code.lines[i] == line) {
                pcs.add(code.starts[i]);
            }
        }
        if (pcs.isEmpty()) {
            return List.of();
        }
        byte[] bc = code.bytes;
        for (int pc = 0; pc < bc.length; pc += Bytecodes.length(bc, pc)) {
            int from = code.lineAt(pc);
            if (from == line) {
                continue;
            }
            for (long target : Bytecodes.targets(bc, pc)) {
                if (!code.entryStarts.contains(target) && code.lineAt(target) == line) {
                    pcs.add(target);
                }
            }
        }
        List<Location> locations = new ArrayList<>();
        for (long pc : pcs) {
            Location loc = m.locationOfCodeIndex(pc);
            if (loc != null) {
                locations.add(loc);
            }
        }
        return locations;
    }

    /** The branch instructions of {@code line} in {@code m}, with their arms (§9.6). */
    private static List<Site> branchSites(Method m, int line) {
        Code code = code(m);
        if (code == null) {
            return List.of();
        }
        byte[] bc = code.bytes;
        List<Site> sites = new ArrayList<>();
        for (int pc = 0; pc < bc.length; pc += Bytecodes.length(bc, pc)) {
            if (code.lineAt(pc) != line) {
                continue;
            }
            Map<Long, String> arms = Bytecodes.arms(bc, pc);
            if (arms.isEmpty()) {
                continue;
            }
            List<String> names = new ArrayList<>();
            List<Long> targets = new ArrayList<>();
            List<Location> entries = new ArrayList<>();
            for (Map.Entry<Long, String> arm : arms.entrySet()) {
                Location loc = m.locationOfCodeIndex(arm.getKey());
                if (loc != null) {
                    names.add(arm.getValue());
                    targets.add(arm.getKey());
                    entries.add(loc);
                }
            }
            Location at = m.locationOfCodeIndex(pc);
            if (at != null && !entries.isEmpty()) {
                sites.add(new Site(at, pc, names, targets, entries));
            }
        }
        return sites;
    }

    // ------------------------------------------------------------------ Per-trial state

    private static final class SiteState {
        final int probe;
        final int armBase;
        final Site site;
        final List<BreakpointRequest> requests = new ArrayList<>();
        final boolean[] seen;
        int events;
        boolean exhausted;
        boolean deleted;

        SiteState(int probe, int armBase, Site site) {
            this.probe = probe;
            this.armBase = armBase;
            this.site = site;
            this.seen = new boolean[site.armNames.size()];
        }

        void resetWindow() {
            java.util.Arrays.fill(seen, false);
            events = 0;
            exhausted = false;
        }

        void resetBudget() {
            events = 0;
            exhausted = false;
        }

        boolean allSeen() {
            for (boolean s : seen) {
                if (!s) {
                    return false;
                }
            }
            return true;
        }
    }

    private final class TrialState {
        final List<CribProbeResolver.ResolvedProbe> probes;
        final List<WindowKey> windows;
        final int eventBudget;
        final boolean baseline;
        final List<LineUnit> lines = new ArrayList<>();
        final List<SiteState> sites = new ArrayList<>();
        final Map<String, List<Integer>> dynamicWatchers = new LinkedHashMap<>();
        final Set<String> preparedDynamicClasses = new java.util.HashSet<>();
        final List<ClassPrepareRequest> classPrepareRequests = new ArrayList<>();
        final List<LineUnit> windowDynamicLines = new ArrayList<>();
        final List<SiteState> windowDynamicSites = new ArrayList<>();
        final Map<String, Integer> dynamicSiteArmBase = new HashMap<>();
        final List<Map<Integer, Set<String>>> reachedIn = new ArrayList<>();
        final List<List<Arm>> arms = new ArrayList<>();
        final Map<ThreadReference, List<SiteState>> pending =
                new java.util.concurrent.ConcurrentHashMap<>();
        final Map<Integer, CountDownLatch> closeLatches = new LinkedHashMap<>();
        volatile int current = -1;
        volatile String failure;

        TrialState(
                List<CribProbeResolver.ResolvedProbe> probes,
                List<WindowKey> windows,
                int eventBudget,
                boolean baseline) {
            this.probes = probes;
            this.windows = windows;
            this.eventBudget = Math.max(1, eventBudget);
            this.baseline = baseline;
            for (int i = 0; i < probes.size(); i++) {
                reachedIn.add(newReach());
            }
        }

        synchronized void fail(String reason) {
            if (failure == null) {
                failure = reason;
            }
        }

        synchronized CountDownLatch closeLatch(int w) {
            return closeLatches.computeIfAbsent(w, k -> new CountDownLatch(1));
        }

        synchronized void releaseAllLatches() {
            for (CountDownLatch latch : closeLatches.values()) {
                latch.countDown();
            }
        }

        private void mark(Map<Integer, Set<String>> reach) {
            int w = current;
            if (w < 0) {
                return;
            }
            WindowKey key = windows.get(w);
            reach.computeIfAbsent(key.caseIndex(), k -> new TreeSet<>()).add(key.mode());
        }

        void recordLine(int probe) {
            mark(reachedIn.get(probe));
        }

        void recordArm(SiteState site, int arm) {
            mark(arms.get(site.probe).get(site.armBase + arm).reachedIn());
            site.seen[arm] = true;
            if (site.allSeen()) {
                deleteSite(site);
            }
        }

        /** Counts one event of a branch site against its budget; false once it is exhausted. */
        boolean countSiteEvent(SiteState site) {
            if (site.exhausted) {
                return false;
            }
            if (++site.events > eventBudget) {
                site.exhausted = true;
                for (int a = 0; a < site.seen.length; a++) {
                    if (!site.seen[a]) {
                        mark(arms.get(site.probe).get(site.armBase + a).exhaustedIn());
                    }
                }
                return false;
            }
            return true;
        }
    }

    // ------------------------------------------------------------------ Bytecode decoding

    /** Just enough of the JVM instruction set to walk a method's code and find its branches. */
    static final class Bytecodes {
        private static final int[] LENGTHS = new int[256];

        static {
            java.util.Arrays.fill(LENGTHS, 1);
            for (int op : new int[] {0x10, 0x12, 0xa9, 0xbc}) {
                LENGTHS[op] = 2; // bipush, ldc, ret, newarray
            }
            for (int op = 0x15; op <= 0x19; op++) {
                LENGTHS[op] = 2; // iload .. aload
            }
            for (int op = 0x36; op <= 0x3a; op++) {
                LENGTHS[op] = 2; // istore .. astore
            }
            for (int op : new int[] {0x11, 0x13, 0x14, 0x84, 0xbb, 0xbd, 0xc0, 0xc1, 0xc6, 0xc7}) {
                LENGTHS[op] = 3; // sipush, ldc_w, ldc2_w, iinc, new, anewarray, checkcast, ...
            }
            for (int op = 0x99; op <= 0xa8; op++) {
                LENGTHS[op] = 3; // if*, goto, jsr
            }
            for (int op = 0xb2; op <= 0xb8; op++) {
                LENGTHS[op] = 3; // field access and invokes but invokeinterface / invokedynamic
            }
            LENGTHS[0xb9] = 5; // invokeinterface
            LENGTHS[0xba] = 5; // invokedynamic
            LENGTHS[0xc5] = 4; // multianewarray
            LENGTHS[0xc8] = 5; // goto_w
            LENGTHS[0xc9] = 5; // jsr_w
        }

        private Bytecodes() {}

        static int length(byte[] code, int pc) {
            int op = code[pc] & 0xff;
            switch (op) {
                case 0xaa -> { // tableswitch
                    int base = pc + 1 + pad(pc);
                    int low = s32(code, base + 4);
                    int high = s32(code, base + 8);
                    return base - pc + 12 + 4 * (high - low + 1);
                }
                case 0xab -> { // lookupswitch
                    int base = pc + 1 + pad(pc);
                    return base - pc + 8 + 8 * s32(code, base + 4);
                }
                case 0xc4 -> { // wide
                    return (code[pc + 1] & 0xff) == 0x84 ? 6 : 4;
                }
                default -> {
                    return LENGTHS[op];
                }
            }
        }

        /** Every jump target of the instruction at {@code pc}. */
        static List<Long> targets(byte[] code, int pc) {
            int op = code[pc] & 0xff;
            if ((op >= 0x99 && op <= 0xa8) || op == 0xc6 || op == 0xc7) {
                return List.of((long) (pc + s16(code, pc + 1)));
            }
            if (op == 0xc8 || op == 0xc9) {
                return List.of((long) (pc + s32(code, pc + 1)));
            }
            if (op == 0xaa || op == 0xab) {
                return new ArrayList<>(arms(code, pc).keySet());
            }
            return List.of();
        }

        /**
         * The arms of a branch instruction, by distinct target in code order of discovery: {@code
         * next} and {@code jump} for a conditional jump, {@code default} and {@code case k} for a
         * switch. Empty for any other instruction.
         */
        static Map<Long, String> arms(byte[] code, int pc) {
            int op = code[pc] & 0xff;
            Map<Long, String> arms = new LinkedHashMap<>();
            if ((op >= 0x99 && op <= 0xa6) || op == 0xc6 || op == 0xc7) {
                arms.put((long) (pc + 3), "next");
                arms.merge((long) (pc + s16(code, pc + 1)), "jump", (a, b) -> a + ", " + b);
                return arms;
            }
            if (op == 0xaa) {
                int base = pc + 1 + pad(pc);
                arms.put((long) (pc + s32(code, base)), "default");
                int low = s32(code, base + 4);
                int high = s32(code, base + 8);
                for (int k = low; k <= high; k++) {
                    long target = (long) pc + s32(code, base + 12 + 4 * (k - low));
                    arms.merge(target, "case " + k, (a, b) -> a + ", " + b);
                }
                return arms;
            }
            if (op == 0xab) {
                int base = pc + 1 + pad(pc);
                arms.put((long) (pc + s32(code, base)), "default");
                int pairs = s32(code, base + 4);
                for (int i = 0; i < pairs; i++) {
                    int key = s32(code, base + 8 + 8 * i);
                    long target = (long) pc + s32(code, base + 12 + 8 * i);
                    arms.merge(target, "case " + key, (a, b) -> a + ", " + b);
                }
                return arms;
            }
            return arms;
        }

        private static int pad(int pc) {
            return (4 - ((pc + 1) % 4)) % 4;
        }

        private static int s16(byte[] code, int at) {
            return (short) (((code[at] & 0xff) << 8) | (code[at + 1] & 0xff));
        }

        private static int s32(byte[] code, int at) {
            return ((code[at] & 0xff) << 24)
                    | ((code[at + 1] & 0xff) << 16)
                    | ((code[at + 2] & 0xff) << 8)
                    | (code[at + 3] & 0xff);
        }
    }
}
