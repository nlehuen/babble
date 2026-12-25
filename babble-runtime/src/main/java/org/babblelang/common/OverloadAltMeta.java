package org.babblelang.common;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Target-neutral metadata for one alternative in an {@code overload (...)} set ({@code BIP021}),
 * together with pure descriptor-based specificity matching shared by the JVM runtime and the
 * WebAssembly 3.0 backend.
 */
public final class OverloadAltMeta {

    public static final Map<String, Integer> DESC_NUMERIC_RANKS =
            Map.of("byte", 0, "short", 1, "int", 2, "long", 3, "float", 4, "double", 5);

    public final String signatureKey;
    public final String display;
    public final int minArity;
    public final int maxArity;
    public final int restIndex;
    public final String[] paramDescriptors;

    public OverloadAltMeta(
            String signatureKey,
            String display,
            int minArity,
            int maxArity,
            int restIndex,
            String[] paramDescriptors) {
        this.signatureKey = signatureKey;
        this.display = display;
        this.minArity = minArity;
        this.maxArity = maxArity;
        this.restIndex = restIndex;
        this.paramDescriptors = paramDescriptors;
    }

    /** Decodes a component encoded with {@code %25} / {@code %2C} / {@code %7C}. */
    public static String decodeComponent(String component) {
        StringBuilder result = new StringBuilder(component.length());
        for (int i = 0; i < component.length(); i++) {
            char c = component.charAt(i);
            if (c == '%' && i + 2 < component.length()) {
                String hex = component.substring(i + 1, i + 3);
                switch (hex) {
                    case "25" -> {
                        result.append('%');
                        i += 2;
                        continue;
                    }
                    case "2C" -> {
                        result.append(',');
                        i += 2;
                        continue;
                    }
                    case "7C" -> {
                        result.append('|');
                        i += 2;
                        continue;
                    }
                    default -> {}
                }
            }
            result.append(c);
        }
        return result.toString();
    }

    public static String descriptorTag(String desc) {
        int bar = desc.indexOf('|');
        return bar >= 0 ? desc.substring(0, bar) : desc;
    }

    public static String descriptorPayload(String desc) {
        int first = desc.indexOf('|');
        int second = first >= 0 ? desc.indexOf('|', first + 1) : -1;
        return second >= 0 ? desc.substring(second + 1) : "";
    }

    /**
     * Returns all candidate signature keys from {@code candidates} that accept {@code
     * signatureKey}, ordered from most specific to least specific (exact match first), for
     * closed-world Wasm {@code OverloadSelect} lowering ({@code BIP025-I5}).
     */
    public static List<String> matchingKeysBySpecificity(
            Collection<OverloadAltMeta> candidates, String signatureKey) {
        if (signatureKey == null) {
            return List.of();
        }
        int hash = signatureKey.lastIndexOf('#');
        String paramsPart = hash >= 0 ? signatureKey.substring(0, hash) : signatureKey;
        String[] targetDescs = paramsPart.isEmpty() ? new String[0] : paramsPart.split(";", -1);

        Map<String, OverloadAltMeta> unique = new LinkedHashMap<>();
        for (OverloadAltMeta m : candidates) {
            if (m != null && m.signatureKey != null) {
                unique.putIfAbsent(m.signatureKey, m);
            }
        }
        List<OverloadAltMeta> matching = new ArrayList<>();
        boolean hasExact = false;
        for (OverloadAltMeta m : unique.values()) {
            if (signatureKey.equals(m.signatureKey)) {
                hasExact = true;
            } else if (acceptsDescriptors(m, targetDescs)) {
                matching.add(m);
            }
        }
        List<String> ordered = new ArrayList<>(matching.size() + 1);
        if (hasExact) {
            ordered.add(signatureKey);
        }
        List<OverloadAltMeta> remaining = new ArrayList<>(matching);
        while (!remaining.isEmpty()) {
            int bestIdx = 0;
            for (int i = 1; i < remaining.size(); i++) {
                if (isMoreSpecificMeta(
                        remaining.get(i), remaining.get(bestIdx), targetDescs.length)) {
                    bestIdx = i;
                }
            }
            ordered.add(remaining.remove(bestIdx).signatureKey);
        }
        return ordered;
    }

    public static boolean acceptsDescriptors(OverloadAltMeta m, String[] targetDescs) {
        int n = targetDescs.length;
        if (n < m.minArity || n > m.maxArity) {
            return false;
        }
        for (int i = 0; i < n; i++) {
            if (!descriptorAccepts(paramDescAt(m, i), targetDescs[i])) {
                return false;
            }
        }
        return true;
    }

    public static String paramDescAt(OverloadAltMeta m, int index) {
        int slot = (m.restIndex >= 0 && index >= m.restIndex) ? m.restIndex : index;
        return slot < m.paramDescriptors.length ? m.paramDescriptors[slot] : "";
    }

    public static boolean descriptorAccepts(String paramDesc, String argDesc) {
        if (paramDesc.isEmpty() || paramDesc.equals(argDesc)) {
            return true;
        }
        String pTag = descriptorTag(paramDesc);
        String aTag = descriptorTag(argDesc);
        if ("union".equals(aTag)) {
            return matchComponents(argDesc, paramDesc, true, true);
        }
        if ("union".equals(pTag)) {
            return matchComponents(paramDesc, argDesc, false, false);
        }
        if ("inter".equals(pTag)) {
            return matchComponents(paramDesc, argDesc, true, false);
        }
        if ("inter".equals(aTag)) {
            return matchComponents(argDesc, paramDesc, false, true);
        }
        if ("any".equals(pTag)) {
            return !"null".equals(aTag) && !argDesc.isEmpty();
        }
        int pr = DESC_NUMERIC_RANKS.getOrDefault(pTag, -1);
        int ar = DESC_NUMERIC_RANKS.getOrDefault(aTag, -1);
        if (pr >= 0 && ar >= 0) {
            return ar <= pr;
        }
        if ("fn".equals(pTag) && "fn".equals(aTag)) {
            int pArity = fnDescriptorArity(paramDesc);
            int aArity = fnDescriptorArity(argDesc);
            return pArity >= 0 && pArity == aArity;
        }
        if ("java".equals(pTag)) {
            Class<?> pc = resolveClass(descriptorPayload(paramDesc));
            Class<?> ac =
                    "string".equals(aTag)
                            ? String.class
                            : ("java".equals(aTag)
                                    ? resolveClass(descriptorPayload(argDesc))
                                    : null);
            return pc != null && ac != null && pc.isAssignableFrom(ac);
        }
        return false;
    }

    private static boolean matchComponents(
            String compound, String other, boolean all, boolean compoundIsArg) {
        String payload = descriptorPayload(compound);
        for (String enc : payload.split(",", -1)) {
            String comp = decodeComponent(enc);
            boolean ok =
                    compoundIsArg ? descriptorAccepts(other, comp) : descriptorAccepts(comp, other);
            if (ok != all) {
                return ok;
            }
        }
        return all;
    }

    public static boolean isMoreSpecificMeta(OverloadAltMeta a, OverloadAltMeta b, int arity) {
        boolean strictlyBetter = false;
        for (int i = 0; i < arity; i++) {
            String da = paramDescAt(a, i);
            String db = paramDescAt(b, i);
            if (!descriptorAccepts(db, da)) {
                return false;
            }
            if (!descriptorAccepts(da, db)) {
                strictlyBetter = true;
            }
        }
        return strictlyBetter;
    }

    private static int fnDescriptorArity(String desc) {
        int open = desc.indexOf('(');
        if (open < 0) {
            return -1;
        }
        int depth = 0;
        int commas = 0;
        boolean hasNonSpace = false;
        for (int i = open + 1; i < desc.length(); i++) {
            char c = desc.charAt(i);
            if (c == '(') {
                depth++;
                hasNonSpace = true;
            } else if (c == ')') {
                if (depth == 0) {
                    return hasNonSpace ? commas + 1 : 0;
                }
                depth--;
            } else if (c == ',' && depth == 0) {
                commas++;
            } else if (c != ' ' && c != '\t') {
                hasNonSpace = true;
            }
        }
        return -1;
    }

    private static Class<?> resolveClass(String desc) {
        try {
            return Class.forName(desc);
        } catch (ClassNotFoundException e) {
            return null;
        }
    }
}
