package org.babblelang.llm;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Gemma 4 inference, chat format, and the OpenAI-compatible server, on {@link SyntheticGemma4}. */
class LlmGemma4TestCase {
    @TempDir static Path tempDir;

    private static Path moe;
    private static Path perLayer;
    private static Path moeF32;
    private static Path perLayerF32;

    @BeforeAll
    static void writeModels() throws Exception {
        moe = tempDir.resolve("gemma4-moe.gguf");
        perLayer = tempDir.resolve("gemma4-per-layer.gguf");
        SyntheticGemma4.writeMoe(moe, false);
        SyntheticGemma4.writePerLayer(perLayer, false);
        moeF32 = tempDir.resolve("gemma4-moe-f32.gguf");
        perLayerF32 = tempDir.resolve("gemma4-per-layer-f32.gguf");
        SyntheticGemma4.writeMoe(moeF32, true);
        SyntheticGemma4.writePerLayer(perLayerF32, true);
    }

    private static String path(Path p) {
        return p.toString().replace("\\", "\\\\");
    }

    /**
     * Runs {@code count} tokens in two steps and returns the bits of the last logits. Each step
     * leaves the KV caches of sliding-window layers {@code slack} tokens beyond the window.
     */
    private static String logitsDriver(Path model, int count, int prefill, int back, int slack) {
        return """
        def io = import("std/io")
        def gguf = import("./gguf.ba")
        def g4 = import("./gemma4.ba")
        def run = fn io (mf: mut io.MappedFile): string -> (
            def meta = gguf.parseHeader(mf)
            def model = g4.loadWeights(mf, meta, g4.readConfig(meta))
            def state = g4.allocateState(model, 2048, %5$d)
            def ids = list of int ()
            ids.add(2)
            for i in 1..<%2$d do (ids.add(17 + (i * i * 31 + i * 7) %% 360))
            def first = list of int ()
            for i in 0..<%3$d do (first.add(ids.at(i)))
            g4.runTokens(model, first, state, false)
            # Go back, and run the last tokens again
            if not state.canTruncate(%3$d - %4$d) then (throw exception("cannot go back"))
            state.truncate(%3$d - %4$d)
            def rest = list of int ()
            for i in %3$d - %4$d..<%2$d - 1 do (rest.add(ids.at(i)))
            g4.runTokens(model, rest, state, false)
            def logits = g4.runTokens(model, list(ids.at(%2$d - 1)), state)!
            var out = ""
            for v in logits.toList() do (out = out + java.lang.Float.floatToRawIntBits(v) + ",")
            out
        )
        io.using(io.fs.mmapRead("%1$s"), run)
        """
                .formatted(path(model), count, prefill, back, slack);
    }

    private static void assertLogits(Path model, int count, int best, float... expected)
            throws Exception {
        int prefill = count - 8;
        int back = Math.min(70, prefill / 2);
        String out =
                LlmInferTestCase.evalMode(
                        "compile", 2, logitsDriver(model, count, prefill, back, 100));
        float[] logits = LlmInferTestCase.parseBitsList(out);
        int argmax = 0;
        for (int i = 0; i < logits.length; i++) {
            argmax = logits[i] > logits[argmax] ? i : argmax;
        }
        Assertions.assertEquals(best, argmax);
        for (int i = 0; i < expected.length; i++) {
            Assertions.assertEquals(expected[i], logits[i], 0.02f, "logit " + i);
        }
    }

    // The expected logits are the output of llama.cpp for the same tokens. The weights are
    // dequantized, since quantized kernels also round the activations, each in their own way.

    @Test
    void mixtureOfExpertsMatchesLlamaCpp() throws Exception {
        assertLogits(moeF32, 30, 371, 2.1075f, -1.7679f, 1.5653f, -0.2288f, 1.1367f, -1.7195f);
        assertLogits(moeF32, 700, 221, 0.7739f, 1.1971f, 1.3146f, -2.7157f, 1.6780f, 1.0836f);
    }

    @Test
    void perLayerEmbeddingsAndSharedKvMatchLlamaCpp() throws Exception {
        assertLogits(
                perLayerF32, 30, 371, 0.8270f, -0.4161f, 1.9198f, -3.1652f, -1.4254f, -2.2024f);
        assertLogits(perLayerF32, 700, 377, -3.5756f, -0.0354f, 0.6466f, 1.9368f, 1.1239f, 1.0943f);
    }

    @Test
    void logitsAreBitIdenticalAcrossAllModes() throws Exception {
        for (Path model : new Path[] {moe, perLayer}) {
            String driver = logitsDriver(model, 24, 16, 3, 0);
            String interpreted = LlmInferTestCase.evalMode("interpret", 0, driver);
            for (int opt = 0; opt <= 2; opt++) {
                Assertions.assertEquals(
                        interpreted, LlmInferTestCase.evalMode("compile", opt, driver), "-O" + opt);
            }
        }
    }

    /**
     * Saves 200 tokens of a conversation, then runs the last 12 of 212 tokens in a new state that
     * loaded them. {@code between} changes the saved files. Returns the number of loaded tokens,
     * whether the logits are those of an uninterrupted run, and the sorted file names.
     */
    private static String reload(Path model, String dir, String between) throws Exception {
        String driver =
                """
                def col = import("std/collections")
                def io = import("std/io")
                def gguf = import("./gguf.ba")
                def g4 = import("./gemma4.ba")
                def store = import("./kvstore.ba")
                def dir = "%s"
                def run = fn io (mf: mut io.MappedFile): string -> (
                    def meta = gguf.parseHeader(mf)
                    def model = g4.loadWeights(mf, meta, g4.readConfig(meta))
                    def range = fn (from: int, to: int): list of int -> (
                        def out = list of int ()
                        for i in from..<to do (out.add(if i == 0 then (2) else (17 + (i * i * 31 + i * 7) %% 360)))
                        out
                    )
                    def bits = fn (state: mut g4.Gemma4State, from: int): string -> (
                        def logits = g4.runTokens(model, range(from, 212), state)!
                        var out = ""
                        for v in logits.toList() do (out = out + java.lang.Float.floatToRawIntBits(v) + ",")
                        out
                    )
                    var hash = store.modelHash(mf, meta)
                    def first = g4.allocateState(model, 2048, 64)
                    def writer = store.KvStore()
                    writer.load(dir, hash, model, first, 2048, 0)
                    g4.runTokens(model, range(0, 100), first, false)
                    writer.save(model, first, range(0, 100))
                    g4.runTokens(model, range(100, 140), first, false)
                    first.dropOld(0)
                    g4.runTokens(model, range(140, 200), first, false)
                    writer.save(model, first, range(0, 200))
                %s
                    def second = g4.allocateState(model, 2048, 64)
                    def reader = store.KvStore()
                    def tokens = reader.load(dir, hash, model, second, 2048, 0)
                    def n = tokens.size()
                    def same = tokens == range(0, n) and second.count == n
                    def whole = g4.allocateState(model, 2048, 64)
                    if n > 0 then (g4.runTokens(model, range(0, n), whole, false))
                    def equal = bits(second, n) == bits(whole, n)
                    reader.save(model, second, range(0, 212))
                    def names = list of string ()
                    for name in io.fs.listDir(dir) do (names.add(name))
                    col.sort(names)
                    var out = "" + n + " " + same + " " + equal
                    for name in names do (out = out + " " + name.replace("kv-", "").replace(".bin", ""))
                    out
                )
                io.using(io.fs.mmapRead("%s"), run)
                """
                        .formatted(path(tempDir.resolve(dir)), between.indent(4), path(model));
        return LlmInferTestCase.evalMode("compile", 2, driver);
    }

    @Test
    void savedKvCacheContinuesTheConversation() throws Exception {
        // The window file of the first page is gone, since its tokens left the window of 8.
        String all = "0-global 1-global 1-window 2-global 2-window";
        Assertions.assertEquals("192 true true " + all, reload(moe, "kv-moe", ""));
        Assertions.assertEquals("192 true true " + all, reload(perLayer, "kv-per-layer", ""));
    }

    @Test
    void unusableKvCacheFilesAreReplaced() throws Exception {
        String flip =
                """
                def name = dir + "/kv-%s.bin"
                def bytes = io.fs.readBytes(name)
                bytes.at(%s) = byte(bytes.at(%s) ^ 1)
                io.fs.writeBytes(name, bytes)
                """;
        String files = " 0-global 1-global 1-window 2-global 2-window";
        // Page 0 has no window file any more, so the conversation can't stop after page 0.
        Assertions.assertEquals(
                "0 true true 0-global 0-window 1-global 1-window 2-global 2-window",
                reload(moe, "kv-payload", flip.formatted("1-global", "5000", "5000")));
        Assertions.assertEquals(
                "128 true true" + files,
                reload(moe, "kv-tokens", flip.formatted("2-global", "30", "30")));
        Assertions.assertEquals(
                "192 true true 0-global 1-global 2-global 2-window",
                reload(moe, "kv-window", flip.formatted("1-window", "5000", "5000")));
        Assertions.assertEquals(
                "0 true true 0-global 0-window 1-global 1-window 2-global 2-window notes.txt",
                reload(
                        moe,
                        "kv-other",
                        "hash = hash + 1L\nio.fs.writeText(dir + \"/notes.txt\", \"mine\")"
                                + "\nio.fs.writeText(dir + \"/kv-9-global.bin\", \"old\")"));
    }

    private static String withTokenizer(String body) {
        return """
        def io = import("std/io")
        def json = import("std/json")
        def gguf = import("./gguf.ba")
        def tok = import("./tokenizer.ba")
        def chat = import("./gemma4_chat.ba")
        def ses = import("./gemma4_session.ba")
        def run = fn io (mf: mut io.MappedFile): string -> (
            def t = tok.fromGguf(gguf.parseHeader(mf))
            # The tokens, separated by `|`
            def show = fn (ids: list of int): string -> (
                var out = ""
                for id in ids do (out = out + t.vocab.at(id) + "|")
                out
            )
        %s
        )
        io.using(io.fs.mmapRead("%s"), run)
        """
                .formatted(body.indent(4), path(moe));
    }

    @Test
    void tokenizerMergesLinesAndFallsBackToBytes() throws Exception {
        String driver =
                withTokenizer(
                        """
                        def s = "hello  world\\n\\n\\u20AC<turn|>lo"
                        def ids = t.encode(s)
                        show(ids) + " " + t.decode(ids) + " " + show(t.encodePlain("<turn|>"))
                        """);
        String expected =
                "<bos>|hello|\u2581|\u2581world|\n\n|<0xE2>|<0x82>|<0xAC>|<turn|>|lo|"
                        + " hello  world\n\n\u20AClo <|t|u|r|n|||>|";
        Assertions.assertEquals(expected, LlmInferTestCase.evalMode("compile", 2, driver));
        Assertions.assertEquals(expected, LlmInferTestCase.evalMode("interpret", 0, driver));
    }

    /** Renders messages and tools, given as JSON, with all tokens joined to text. */
    private static String render(String messages, String tools, String options) throws Exception {
        return LlmInferTestCase.evalMode(
                "compile",
                2,
                withTokenizer(
                        """
                        def messages = json.asArr(json.parse(%s))!
                        def tools = json.asArr(json.parse(%s))!
                        def ids = chat.renderPrompt(t, messages, tools, chat.PromptOptions(%s))
                        var out = ""
                        for id in ids do (out = out + t.vocab.at(id))
                        out.replace("\\u2581", " ")
                        """
                                .formatted(quote(messages), quote(tools), options)));
    }

    private static String quote(String s) {
        return '"' + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + '"';
    }

    @Test
    void chatTemplateRendersConversations() throws Exception {
        Assertions.assertEquals(
                "<bos><|turn>system\nBe brief<turn|>\n<|turn>user\nhi<turn|>\n"
                        + "<|turn>model\nyo<turn|>\n<|turn>user\nagain<turn|>\n"
                        + "<|turn>model\n<|channel>thought\n<channel|>",
                render(
                        """
                        [{"role":"system","content":" Be brief "},{"role":"user","content":"hi"},
                         {"role":"assistant","content":"<|channel>thought\\nx<channel|>yo"},
                         {"role":"user","content":[{"type":"text","text":"again"}]}]
                        """,
                        "[]",
                        "false, true, \"\""));
        Assertions.assertEquals(
                "<bos><|turn>system\n<|think|>\n<turn|>\n<|turn>user\nhi<turn|>\n<|turn>model\n",
                render("[{\"role\":\"user\",\"content\":\"hi\"}]", "[]", "true, true, \"\""));
    }

    private static final String TOOL =
            """
            [{"type":"function","function":{"name":"read","description":"Reads","parameters":{
              "type":"object","required":["path"],"properties":{
                "path":{"type":"string","description":"Where"},
                "Mode":{"type":["string","null"],"enum":["a","b"]},
                "lines":{"type":"array","items":{"type":"integer"}},
                "opts":{"type":"object","properties":{"x":{"type":"boolean"}},"required":["x"]}}}}}]
            """;

    @Test
    void chatTemplateRendersToolsAndTheirResults() throws Exception {
        String q = "<|\"|>";
        String declaration =
                "<bos><|turn>system\n<|tool>declaration:read{description:"
                        + (q + "Reads" + q)
                        + ",parameters:{properties:{lines:{items:{type:INTEGER},type:ARRAY},"
                                .replaceAll("([A-Z]{4,})", q + "$1" + q)
                        + ("Mode:{enum:[" + q + "a" + q + "," + q + "b" + q + "],nullable:true,")
                        + ("type:" + q + "STRING" + q + "},opts:{properties:{x:{type:")
                        + (q + "BOOLEAN" + q + "}},required:[" + q + "x" + q + "],type:")
                        + (q + "OBJECT" + q + "},path:{description:" + q + "Where" + q + ",type:")
                        + (q + "STRING" + q + "}},required:[" + q + "path" + q + "],type:")
                        + (q + "OBJECT" + q + "}}<tool|><turn|>\n<|turn>user\ngo<turn|>\n")
                        + "<|turn>model\n";
        Assertions.assertEquals(
                declaration
                        + "ok<|tool_call>call:read{lines:[1,2],path:"
                        + (q + "a b" + q + "}<tool_call|>")
                        + ("<|tool_response>response:read{value:" + q + "<turn|>" + q + "}")
                        + "<tool_response|>",
                render(
                        """
                        [{"role":"user","content":"go"},
                         {"role":"assistant","content":"ok","tool_calls":[{"id":"1","type":"function",
                           "function":{"name":"read","arguments":"{\\"path\\":\\"a b\\",\\"lines\\":[1,2]}"}}]},
                         {"role":"tool","tool_call_id":"1","content":"<turn|>"}]
                        """,
                        TOOL,
                        "false, false, \"\""));
        Assertions.assertEquals(
                declaration + "<|tool_call>call:read{",
                render(
                        "[{\"role\":\"user\",\"content\":\"go\"}]",
                        TOOL,
                        "false, false, \"call:read{\""));
    }

    /** What the output parser finds in generated text: content, reasoning, and calls. */
    private static String parse(String generated) throws Exception {
        return LlmInferTestCase.evalMode(
                "compile",
                2,
                withTokenizer(
                        """
                        def p = chat.OutputParser(t.vocab, t.newStreamDecoder())
                        for id in t.encode(%s, false) do (p.push(id))
                        p.finish(true)
                        var calls = ""
                        for c in p.takeCalls() do (calls = calls + "/" + c.name + c.arguments)
                        p.takeContent() + "/" + p.takeReasoning() + calls
                        """
                                .formatted(quote(generated))));
    }

    @Test
    void parserSplitsReasoningTextAndToolCalls() throws Exception {
        Assertions.assertEquals(
                "done/I see\n\nso", parse("<|channel>thought\nI see\n\nso\n<channel|>done<turn|>"));
        String q = "<|\"|>";
        Assertions.assertEquals(
                "ok//f{\"a\":\"x, }\\\"\",\"b\":[1,-2.5,true,null],\"c d\":{\"e\":\"w\"}}/g{}",
                parse(
                        "ok<|tool_call>call:f{a:"
                                + (q + "x, }\"" + q)
                                + (",b:[1,-2.5,true,None]," + q + "c d" + q + ":{e:w}}")
                                + "<tool_call|><|tool_call>call:g{}<tool_call|>"));
        // Malformed calls stay visible as text.
        Assertions.assertEquals(
                "call:f{a:\"x/", parse("<|tool_call>call:f{a:" + q + "x<tool_call|>"));
    }

    private static HttpResponse<String> send(int port, String path, String body) throws Exception {
        HttpRequest.Builder request =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .timeout(Duration.ofSeconds(60));
        if (body != null) {
            request.POST(HttpRequest.BodyPublishers.ofString(body));
        }
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void serverAnswersOpenAiRequests() throws Exception {
        int port;
        try (ServerSocket free = new ServerSocket(0)) {
            port = free.getLocalPort();
        }
        String driver =
                """
                def io = import("std/io")
                def net = import("std/net")
                def time = import("std/time")
                def gguf = import("./gguf.ba")
                def tok = import("./tokenizer.ba")
                def g4 = import("./gemma4.ba")
                def ses = import("./gemma4_session.ba")
                def server = import("./server.ba")
                def run = fn io (mf: mut io.MappedFile): string -> (
                    def meta = gguf.parseHeader(mf)
                    def model = g4.loadWeights(mf, meta, g4.readConfig(meta))
                    def session = ses.Gemma4Session(model, tok.fromGguf(meta), 256)
                    def greedy = ses.Sampling(0.0f, 1, 1.0f, 1)
                    def config = server.ServerConfig("tiny", greedy, true, true, time.Duration(1L))
                    def listener = net.net.listen(net.SocketAddr("127.0.0.1", %d))
                    for _ in 0..<9 do (server.serveOne(listener, config, session))
                    listener.close()
                    "served"
                )
                io.using(io.fs.mmapRead("%s"), run)
                """
                        .formatted(port, path(moe));
        CompletableFuture<String> served =
                CompletableFuture.supplyAsync(() -> {
                    try {
                        return LlmInferTestCase.evalMode("compile", 2, driver);
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                });
        HttpResponse<String> models = null;
        for (int attempt = 0; models == null; attempt++) {
            try {
                models = send(port, "/v1/models", null);
            } catch (java.net.ConnectException e) {
                Assertions.assertTrue(attempt < 600 && !served.isDone(), "Server did not start");
                Thread.sleep(100);
            }
        }
        Assertions.assertEquals(200, models.statusCode());
        Assertions.assertTrue(models.body().contains("\"id\":\"tiny\""), models.body());

        String chat = "/v1/chat/completions";
        String hi = "\"messages\":[{\"role\":\"user\",\"content\":\"hello world\"}]";
        HttpResponse<String> whole = send(port, chat, "{" + hi + ",\"max_tokens\":6}");
        Assertions.assertEquals(200, whole.statusCode(), whole.body());
        Assertions.assertTrue(whole.body().contains("\"finish_reason\":\"length\""), whole.body());
        Assertions.assertTrue(whole.body().contains("\"completion_tokens\":6"), whole.body());
        Assertions.assertTrue(whole.body().contains("\"cached_tokens\":0"), whole.body());

        // The same request again only runs the last prompt token, and gives the same answer.
        String again = send(port, chat, "{" + hi + ",\"max_tokens\":6}").body();
        Assertions.assertFalse(again.contains("\"cached_tokens\":0"), again);
        Assertions.assertEquals(message(whole.body()), message(again));

        HttpResponse<String> stream =
                send(
                        port,
                        chat,
                        "{"
                                + hi
                                + ",\"max_tokens\":6,\"stream\":true,"
                                + "\"stream_options\":{\"include_usage\":true}}");
        Assertions.assertEquals(
                "text/event-stream", stream.headers().firstValue("content-type").orElse(""));
        Assertions.assertTrue(stream.body().startsWith("data: {\"id\":"), stream.body());
        Assertions.assertTrue(stream.body().contains("{\"role\":\"assistant\"}"), stream.body());
        Assertions.assertTrue(stream.body().contains("\"total_tokens\":"), stream.body());
        Assertions.assertTrue(stream.body().endsWith("data: [DONE]\n\n"), stream.body());
        // With a limit of 1 ns, a comment follows the prompt before the first token of the answer.
        String[] events = stream.body().split("\n\n");
        Assertions.assertTrue(events[0].contains("{\"role\":\"assistant\"}"), stream.body());
        Assertions.assertEquals(": keep-alive", events[1]);

        Assertions.assertEquals(404, send(port, "/v1/nothing", null).statusCode());
        Assertions.assertEquals(405, send(port, chat, null).statusCode());
        Assertions.assertEquals(400, send(port, chat, "not JSON").statusCode());
        HttpResponse<String> image =
                send(
                        port,
                        chat,
                        "{\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"image_url\"}]}]}");
        Assertions.assertEquals(400, image.statusCode());
        Assertions.assertTrue(image.body().contains("only text"), image.body());
        HttpResponse<String> tooLong =
                send(
                        port,
                        chat,
                        "{\"messages\":[{\"role\":\"user\",\"content\":\""
                                + "?".repeat(300)
                                + "\"}]}");
        Assertions.assertEquals(400, tooLong.statusCode());
        Assertions.assertTrue(tooLong.body().contains("context size is 256"), tooLong.body());
        Assertions.assertEquals("served", served.get(30, TimeUnit.SECONDS));
    }

    private static String message(String completion) {
        int start = completion.indexOf("\"message\":");
        return completion.substring(start, completion.indexOf("\"finish_reason\"", start));
    }
}
