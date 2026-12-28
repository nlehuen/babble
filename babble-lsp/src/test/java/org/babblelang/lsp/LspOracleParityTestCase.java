package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.jr.ob.JSON;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Asserts diagnostic parity between the portable {@code babble/types/} checker ({@code
 * oracle=false}) and the authoritative {@code BabbleCoreOracle} ({@code oracle=true}) ({@code
 * BIP095-D7}, {@code BIP095-D8}).
 */
class LspOracleParityTestCase {

    @TempDir Path tmp;

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> diagnosticsFor(String name, String source, boolean oracle)
            throws Exception {
        Path file = tmp.resolve(name);
        Files.writeString(file, source);
        String uri = file.toUri().toString();
        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        try (BabbleLspHost host = new BabbleLspHost(layout, oracle, true)) {
            host.handleLspMessage(
                    """
                    {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"capabilities":{}}}
                    """);
            host.handleLspMessage(
                    JSON.std.asString(
                            Map.of(
                                    "jsonrpc",
                                    "2.0",
                                    "method",
                                    "textDocument/didOpen",
                                    "params",
                                    Map.of(
                                            "textDocument",
                                            Map.of(
                                                    "uri",
                                                    uri,
                                                    "languageId",
                                                    "babble",
                                                    "version",
                                                    1,
                                                    "text",
                                                    source)))));
            if (oracle) {
                host.drainNotifications();
                host.mergeOracleDiagnosticsJson(uri, 1, host.oracle().analyzeDocumentJson(uri));
            }
            List<Map<String, Object>> last = List.of();
            for (String note : host.drainNotifications()) {
                Map<String, Object> m = JSON.std.mapFrom(note);
                if ("textDocument/publishDiagnostics".equals(m.get("method"))) {
                    Map<String, Object> params = (Map<String, Object>) m.get("params");
                    if (uri.equals(params.get("uri"))) {
                        last = (List<Map<String, Object>>) params.get("diagnostics");
                    }
                }
            }
            return last;
        }
    }

    private static List<String> signatures(List<Map<String, Object>> diags) {
        return diags.stream()
                .map(d -> d.get("code") + ":" + d.get("severity") + ":" + d.get("message"))
                .sorted()
                .toList();
    }

    @Test
    void exactDiagnosticParityOnCoreStaticErrors() throws Exception {
        Map<String, String> cases =
                Map.ofEntries(
                        Map.entry("undef.ba", "def alpha = 1\ndef y = alphb\n"),
                        Map.entry("unknown_type.ba", "def x: Strng = 1\n"),
                        Map.entry("immutable_assign.ba", "def x = 1\nx = 2\n"),
                        Map.entry("not_callable.ba", "def x = 1\nx()\n"),
                        Map.entry("private_outside.ba", "private def x = 1\n"),
                        Map.entry(
                                "export_nested.ba",
                                "def f = fn (): void -> (\n    export def x = 1\n)\n"),
                        Map.entry("while_def.ba", "while def x = 1 do ()\n"),
                        Map.entry("export_var.ba", "export var count = 0\n"),
                        Map.entry(
                                "exposed_private.ba",
                                "def Secret = record (code: int)\n"
                                        + "export def makeSecret = fn (c: int): Secret ->"
                                        + " (Secret(c))\n"),
                        Map.entry(
                                "uninit_field.ba",
                                "def C = class () (\n    def x: int\n    init ()\n)\n"),
                        Map.entry(
                                "double_def_init.ba",
                                "def C = class () (\n"
                                        + "    def x: int\n"
                                        + "    init (\n"
                                        + "        this.x = 1\n"
                                        + "        this.x = 2\n"
                                        + "    )\n"
                                        + ")\n"),
                        Map.entry(
                                "match_non_exhaustive.ba",
                                "def f = fn (b: bool): int -> (\n"
                                        + "    match b case true then (1)\n"
                                        + ")\n"),
                        Map.entry(
                                "match_or_binding.ba",
                                "def f = fn (x: int): int -> (\n"
                                        + "    match x case def a or 2 then (1) else (0)\n"
                                        + ")\n"),
                        // BIP095-I2: Bounded scalar algebra, E0238, E0239, bounded match
                        Map.entry("bound_const_reject.ba", "def x: int(> 0) = 0\n"),
                        Map.entry("bound_empty_disjoint.ba", "def x: int(<= 5, >= 10) = 7\n"),
                        Map.entry("bound_bad_char.ba", "def x: int(> 'a') = 1\n"),
                        Map.entry("bound_overflow_byte.ba", "def x: byte(0..300) = 1\n"),
                        Map.entry("bound_non_discrete.ba", "def x: float(0..10) = 1.0f\n"),
                        Map.entry("bound_empty_range.ba", "def z = 5..<5\n"),
                        Map.entry(
                                "bound_match_missing.ba",
                                "def f = fn (d: int(0..2)): string -> (\n"
                                        + "    match d case 0 then (\"zero\") case 1 then"
                                        + " (\"one\")\n"
                                        + ")\n"),
                        Map.entry(
                                "bound_match_dup.ba",
                                "def f = fn (d: int(0..2)): int -> (\n"
                                        + "    match d case 0 then (1) case 0 then (2) else (3)\n"
                                        + ")\n"),
                        Map.entry("const_overflow_int.ba", "def x = 24 * 60 * 60 * 1000 * 1000\n"),
                        Map.entry(
                                "out_of_range_cmp.ba",
                                "def f = fn (b: byte): bool -> (b == 200)\n"),
                        // BIP095-I3: Capability lattice, QualTypeAst, mutability & stored checks
                        Map.entry("cap_mut_no_this.ba", "def f = fn mut (): void -> ()\n"),
                        Map.entry("cap_mut_on_immut.ba", "def f = fn (x: mut int): int -> (x)\n"),
                        Map.entry(
                                "cap_mut_this_field.ba",
                                "def Box = class (var v: int) (\n"
                                        + "    def bump = fn (): void -> (this.v = 1)\n"
                                        + ")\n"),
                        Map.entry(
                                "cap_mut_param_field.ba",
                                "def Box = class (var v: int)\n"
                                        + "def bump = fn (p: Box): void -> (p.v = 1)\n"),
                        Map.entry(
                                "cap_mut_method_const_shared.ba",
                                "def xs: shared list of int = list(1, 2)\n" + "xs.add(3)\n"),
                        Map.entry(
                                "cap_pass_const_to_mut.ba",
                                "def addOne = fn (xs: mut list of int): void -> (xs.add(1))\n"
                                        + "def xs: shared list of int = list(1)\n"
                                        + "addOne(xs)\n"),
                        Map.entry(
                                "cap_slice_stored.ba",
                                "def Holder = class (def s: slice of int)\n"),
                        Map.entry(
                                "cap_sync_reject_class.ba",
                                "def Box = class (var v: int)\ndef x: Sync = Box(1)\n"),
                        // BIP095-I4: Effect checker, WTO fixpoint, nothrow, forever, DeadException
                        Map.entry(
                                "eff_io_in_pure.ba",
                                "def greet = fn (s: string): void -> (println(s))\n"),
                        Map.entry(
                                "eff_io_in_volatile.ba",
                                "def greet = fn volatile (s: string): void -> (println(s))\n"),
                        Map.entry(
                                "eff_volatile_in_pure.ba",
                                "var counter = 0\ndef read = fn (): int -> (counter)\n"),
                        Map.entry(
                                "eff_nothrow_viol.ba",
                                "def bad = fn nothrow (a: int, b: int): int -> (a // b)\n"),
                        Map.entry(
                                "eff_while_true_forever.ba",
                                "def spin = fn (): int -> (\n"
                                        + "    var x = 0\n"
                                        + "    while true do (x += 1)\n"
                                        + "    x\n"
                                        + ")\n"),
                        Map.entry(
                                "eff_recurse_forever.ba", "def spin = fn (): int -> (recurse())\n"),
                        Map.entry(
                                "eff_dead_exception.ba",
                                "def f = fn (): int -> (\n    exception(\"oops\")\n    1\n)\n"),
                        Map.entry(
                                "eff_unused_pure.ba",
                                "def f = fn (x: int): int -> (\n    x + 1\n    x\n)\n"),
                        Map.entry(
                                "eff_unreachable_catch.ba",
                                "def f = fn (x: int): int -> (\n"
                                        + "    try (x + 1) catch (0)\n"
                                        + ")\n"),
                        // BIP099: sealed interface exhaustiveness parity
                        Map.entry(
                                "sealed_non_exhaustive.ba",
                                "def Shape = sealed interface ()\n"
                                        + "def Dot = record () implements Shape\n"
                                        + "def Line = record (len: int) implements Shape\n"
                                        + "def area = fn (s: Shape): int -> (\n"
                                        + "    match s case is Dot then (0)\n"
                                        + ")\n"),
                        Map.entry(
                                "cap_default_aliases_outer.ba",
                                "def Counter = class (var n: int)\n"
                                        + "def c = Counter(1)\n"
                                        + "def f = fn volatile (a: mut Counter, b: Counter = c): int -> (a.n += 1; b.n)\n"
                                        + "println(f(c))\n"),
                        Map.entry(
                                "cap_default_aliases_earlier_param.ba",
                                "def f = fn (a: mut list of int, b: list of int = a): int -> (a.clear(); b.size())\n"
                                        + "def xs = list(1, 2)\n"
                                        + "println(f(xs))\n"),
                        Map.entry(
                                "cap_default_disjoint.ba",
                                "def Counter = class (var n: int)\n"
                                        + "def c = Counter(1)\n"
                                        + "def d = Counter(5)\n"
                                        + "def f = fn volatile (a: mut Counter, b: Counter = c): int -> (a.n += 1; b.n)\n"
                                        + "println(f(d))\n"
                                        + "println(f(c, d))\n"),
                        Map.entry(
                                "cap_default_shadowed_name.ba",
                                "def Counter = class (var n: int)\n"
                                        + "def c = Counter(1)\n"
                                        + "def f = fn volatile (a: mut Counter, b: Counter = c): int -> (a.n += 1; b.n)\n"
                                        + "def g = fn volatile (): int -> (def c = Counter(9); f(c))\n"
                                        + "println(g())\n"),
                        // BIP095-I5: AliasHeap, BorrowLiveness (E0305), CallTransfer exclusivity
                        // (E0306), parallel DRF
                        Map.entry(
                                "p5_use_after_move.ba",
                                "def f = fn (): int -> (\n"
                                        + "    def xs = list(1, 2)\n"
                                        + "    def ys = move(xs)\n"
                                        + "    xs.size() + ys.size()\n"
                                        + ")\n"),
                        Map.entry(
                                "p5_mut_exclusivity.ba",
                                "def Box = class (var v: int)\n"
                                        + "def swap = fn (a: mut Box, b: mut Box): void -> (\n"
                                        + "    def tmp = a.v\n"
                                        + "    a.v = b.v\n"
                                        + "    b.v = tmp\n"
                                        + ")\n"
                                        + "def b = Box(1)\n"
                                        + "swap(b, b)\n"),
                        Map.entry(
                                "p5_parallel_double_move.ba",
                                "def xs = list(1, 2)\n"
                                        + "parallel (\n"
                                        + "    def a = move(xs)\n"
                                        + "    def b = move(xs)\n"
                                        + ") then (a.size() + b.size())\n"),
                        // BIP095-I6: Tensor & dimension algebra, Einsum, dependent records
                        Map.entry(
                                "p6_tensor_invalid_dtype.ba",
                                "def f = fn (x: tensor of (string, 2)): int -> (x.rank())\n"),
                        Map.entry(
                                "p6_tensor_half_float_mix.ba",
                                "def f = fn (a: float16, b: bfloat16): float -> (a + b)\n"),
                        Map.entry(
                                "p6_tensor_dtype_mismatch.ba",
                                "def f = fn (a: tensor of (float, 2), b: tensor of (double, 2)): any -> (a + b)\n"),
                        Map.entry(
                                "p6_tensor_dup_label.ba",
                                "def f = fn (x: tensor of (float, b: 2, b: 3)): int -> (x.rank())\n"),
                        Map.entry(
                                "p6_tensor_label_mismatch.ba",
                                "def f = fn (a: tensor of (float, batch: 2)): tensor of (float, seq: 2) -> (a)\n"),
                        Map.entry(
                                "p6_tensor_dim_mismatch.ba",
                                "def f = fn (a: tensor of (float, 2, 3)): tensor of (float, 2, 4) -> (a)\n"),
                        Map.entry(
                                "p6_tensor_reshape_mismatch.ba",
                                "def f = fn (a: tensor of (float, 2, 3)): any -> (a.reshape of (2, 4) ())\n"),
                        Map.entry(
                                "p6_tensor_broadcast_mismatch.ba",
                                "def f = fn (a: tensor of (float, 2, 3), b: tensor of (float, 2, 4)): any -> (a + b)\n"),
                        Map.entry(
                                "p6_tensor_matmul_mismatch.ba",
                                "def f = fn (a: tensor of (float, 2, 3), b: tensor of (float, 4, 5)): any -> (a.matmul(b))\n"),
                        Map.entry(
                                "p6_tensor_einsum_bad_out.ba",
                                "def f = fn (a: tensor of (float, 2, 3), b: tensor of (float, 3, 4)): any -> (tensor.einsum(\"ij,jk->iz\", a, b))\n"),
                        Map.entry(
                                "p6_tensor_path_var_root.ba",
                                "def f = fn (): int -> (\n"
                                        + "    var n: dim = 4 as dim\n"
                                        + "    n = 5 as dim\n"
                                        + "    def t = (tensor of (float, n)).zeros()\n"
                                        + "    t.rank()\n"
                                        + ")\n"),
                        Map.entry(
                                "p6_tensor_dim_refinement_bad.ba",
                                "def Cfg = record (d: dim)\n"
                                        + "def f = fn (c: Cfg of (missing = 4)): int -> (c.d)\n"),
                        Map.entry(
                                "p6_tensor_mut_reject.ba",
                                "def f = fn (x: mut tensor of (float, 2)): int -> (x.rank())\n"),
                        // BIP100: frozen element reads (D1), pure-call var-field narrowing (D2),
                        // and actionable capability help lines (D3)
                        Map.entry(
                                "bip100_frozen_elem_ok.ba",
                                "def build = fn (src: shared list of string): shared map of (string, list of string) -> (\n"
                                        + "    def fields = map of (string, list of string) ()\n"
                                        + "    fields.put(\"a\", src)\n"
                                        + "    def first = fields.get(\"a\")\n"
                                        + "    if first != null then (fields.put(\"b\", first))\n"
                                        + "    freeze(fields)\n"
                                        + ")\n"),
                        Map.entry(
                                "bip100_live_keyset_blocks_freeze.ba",
                                "def bad = fn (p: shared list of string): int -> (\n"
                                        + "    def m = map of (string, list of string) ()\n"
                                        + "    m.put(\"a\", p)\n"
                                        + "    def keys = m.keySet()\n"
                                        + "    def first = m.get(\"a\")!\n"
                                        + "    m.put(\"b\", first)\n"
                                        + "    def f: shared map of (string, list of string) = freeze(m)\n"
                                        + "    keys.clear()\n"
                                        + "    f.size()\n"
                                        + ")\n"),
                        Map.entry(
                                "bip100_hint_closure_mut_this.ba",
                                "def each = fn calling f (n: int, f: fn (int): void): void -> (for i in 0..<n do (f(i)))\n"
                                        + "def Counter = class (var total: int) (\n"
                                        + "    def step = fn mut (i: int): void -> (this.total += i)\n"
                                        + "    def run = fn mut io (n: int): void -> (each(n, fn (i: int) -> (this.step(i))))\n"
                                        + ")\n"),
                        Map.entry(
                                "bip100_hint_borrowed_return.ba",
                                "def names = fn (): list of string -> (freeze(list(\"a\")))\n"
                                        + "def Holder = class (def xs: list of string)\n"
                                        + "def direct = fn (): shared Holder -> (Holder(names()))\n"
                                        + "def named = fn (): shared Holder -> (\n"
                                        + "    def ns = names()\n"
                                        + "    Holder(ns)\n"
                                        + ")\n"),
                        Map.entry(
                                "bip100_hint_const_shared_on_mut_shared.ba",
                                "def Scope = class (def names: mut list of string) (\n"
                                        + "    def size = fn shared (): int -> (this.names.size())\n"
                                        + ")\n"
                                        + "def read = fn (s: mut shared Scope): int -> (s.size())\n"),
                        Map.entry(
                                "bip100_var_field_pure_java_ok.ba",
                                "def Cell = class (var cap: string?)\n"
                                        + "def j = fn (a: int?, b: string): string -> (\"\" + a + b)\n"
                                        + "def f = fn (c: Cell, s: string, m: map of (string, int), xs: list of int): string -> (\n"
                                        + "    if c.cap != null then (\n"
                                        + "        j(s.length(), c.cap) + j(m.get(s), c.cap) + j(xs.size(), c.cap)\n"
                                        + "    ) else (\"\")\n"
                                        + ")\n"),
                        // BIP106: Open built-in collection interfaces (E0122, E0121, E0312, E0205,
                        // unchecked size >= 0, cross-implementation content equality)
                        Map.entry(
                                "bip106_closed_impl.ba",
                                "def Bad = class () implements array of int\n"),
                        Map.entry(
                                "bip106_closed_extends.ba",
                                "def Bad = interface extends slice of int ()\n"),
                        Map.entry(
                                "bip106_locked_equals.ba",
                                "def Bad = record () implements list of int (\n"
                                        + "    def size = fn (): int -> (0)\n"
                                        + "    def get = fn (i: int): int -> (i)\n"
                                        + "    def equals = fn (o: any?): bool -> (o == null)\n"
                                        + ")\n"),
                        Map.entry(
                                "bip106_readonly_mut_param.ba",
                                "def Ro = record (n: int) implements list of int (\n"
                                        + "    def size = fn (): int -> (this.n)\n"
                                        + "    def get = fn (i: int): int -> (i)\n"
                                        + ")\n"
                                        + "def bump = fn (xs: mut list of int): void -> (xs.add(1))\n"
                                        + "bump(Ro(3))\n"),
                        Map.entry(
                                "bip106_readonly_direct_call.ba",
                                "def Ro = record (n: int) implements list of int (\n"
                                        + "    def size = fn (): int -> (this.n)\n"
                                        + "    def get = fn (i: int): int -> (i)\n"
                                        + ")\n"
                                        + "def r = Ro(3)\n"
                                        + "r.add(1)\n"),
                        Map.entry(
                                "bip106_entry_var_not_sync.ba",
                                "def BadEntry = class (var v: int) implements entry of (string, int) (\n"
                                        + "    def getKey = fn (): string -> (\"k\")\n"
                                        + "    def getValue = fn (): int -> (this.v)\n"
                                        + ")\n"),
                        Map.entry(
                                "bip106_neg_size_no_warn.ba",
                                "def Neg = record () implements list of int (\n"
                                        + "    def size = fn (): int -> (-1)\n"
                                        + "    def get = fn (i: int): int -> (i)\n"
                                        + ")\n"
                                        + "export def isNeg = fn (xs: list of int): bool -> (xs.size() < 0)\n"),
                        Map.entry(
                                "bip106_cross_impl_eq_ok.ba",
                                "def A = record () implements list of int (\n"
                                        + "    def size = fn (): int -> (0)\n"
                                        + "    def get = fn (i: int): int -> (i)\n"
                                        + ")\n"
                                        + "def B = record () implements list of int (\n"
                                        + "    def size = fn (): int -> (0)\n"
                                        + "    def get = fn (i: int): int -> (i)\n"
                                        + ")\n"
                                        + "export def eq = A() == B()\n"),
                        Map.entry(
                                "bip106_nothrow_reject_list_size.ba",
                                "def f = fn nothrow (xs: list of int): int -> (xs.size())\n"),
                        Map.entry(
                                "bip106_nothrow_allow_map_entryset.ba",
                                "def f = fn nothrow (m: map of (string, int)): set of (entry of (string, int)) -> (m.entrySet())\n"));
        for (var entry : cases.entrySet()) {
            List<String> portable =
                    signatures(diagnosticsFor(entry.getKey(), entry.getValue(), false));
            List<String> oracle =
                    signatures(diagnosticsFor(entry.getKey(), entry.getValue(), true));
            assertEquals(
                    oracle,
                    portable,
                    "Mismatch between portable checker and BabbleCoreOracle on " + entry.getKey());
        }
    }

    @SuppressWarnings("unchecked")
    private String hoverFor(String name, String source, int line, int ch, boolean oracle)
            throws Exception {
        Path file = tmp.resolve(name);
        Files.writeString(file, source);
        String uri = file.toUri().toString();
        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        try (BabbleLspHost host = new BabbleLspHost(layout, oracle, true)) {
            host.handleLspMessage(
                    """
                    {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"capabilities":{}}}
                    """);
            host.handleLspMessage(
                    JSON.std.asString(
                            Map.of(
                                    "jsonrpc",
                                    "2.0",
                                    "method",
                                    "textDocument/didOpen",
                                    "params",
                                    Map.of(
                                            "textDocument",
                                            Map.of(
                                                    "uri",
                                                    uri,
                                                    "languageId",
                                                    "babble",
                                                    "version",
                                                    1,
                                                    "text",
                                                    source)))));
            if (oracle) {
                host.drainNotifications();
                host.mergeOracleDiagnosticsJson(uri, 1, host.oracle().analyzeDocumentJson(uri));
            }
            String resp =
                    host.handleLspMessage(
                            JSON.std.asString(
                                    Map.of(
                                            "jsonrpc",
                                            "2.0",
                                            "id",
                                            2,
                                            "method",
                                            "textDocument/hover",
                                            "params",
                                            Map.of(
                                                    "textDocument",
                                                    Map.of("uri", uri),
                                                    "position",
                                                    Map.of("line", line, "character", ch)))));
            Map<String, Object> m = JSON.std.mapFrom(resp);
            Map<String, Object> result = (Map<String, Object>) m.get("result");
            Map<String, Object> contents = (Map<String, Object>) result.get("contents");
            return String.valueOf(contents.get("value"));
        }
    }

    @Test
    void hoverCapabilityParityWithOracle() throws Exception {
        String src = "def f = fn (xs: mut list of int): int -> (xs.size())\n";
        String portable = hoverFor("hover_cap.ba", src, 0, 13, false);
        String oracle = hoverFor("hover_cap.ba", src, 0, 13, true);
        assertEquals(
                true,
                oracle.contains("**Capability:** `mut borrowed`"),
                "Oracle hover should show mut borrowed; oracle=" + oracle);
        assertEquals(
                true,
                portable.contains("**Capability:** `mut borrowed`"),
                "Portable hover should match oracle capability; portable="
                        + portable
                        + " oracle="
                        + oracle);
    }

    @Test
    void hoverEffectsParityWithOracle() throws Exception {
        String src =
                "def add = fn (a: int, b: int): int -> (a + b)\n"
                        + "def div = fn (a: int, b: int): int -> (a // b)\n"
                        + "def log = fn io (s: string): void -> (println(s))\n";
        for (int line = 0; line < 3; line++) {
            String expected =
                    switch (line) {
                        case 0 -> "**Effects:** `nothrow";
                        case 1 -> "**Effects:** `pure";
                        default -> "**Effects:** `io`";
                    };
            String portable = hoverFor("hover_eff.ba", src, line, 5, false);
            String oracle = hoverFor("hover_eff.ba", src, line, 5, true);
            assertEquals(
                    true,
                    oracle.contains(expected),
                    "Oracle hover line " + line + " expected " + expected + "; got=" + oracle);
            assertEquals(
                    true,
                    portable.contains(expected),
                    "Portable hover line "
                            + line
                            + " expected "
                            + expected
                            + "; got="
                            + portable
                            + " oracle="
                            + oracle);
        }
    }
}
