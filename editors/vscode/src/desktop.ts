// Babble VS Code Desktop extension (BIP086-D10).
// Supports:
//   - "auto" (default): JVM `babble -lsp` when Java 25+ & babble-cli JAR are available,
//     with automatic zero-JVM fallback to bundled WasmGC (`babble-lsp-node.mjs` on Node 24+).
//   - "jvm": force JVM `babble -lsp`
//   - "wasm": force zero-JVM WasmGC (`babble-lsp-node.mjs`)

import * as vscode from "vscode";
import * as fs from "node:fs";
import * as path from "node:path";
import { execFileSync } from "node:child_process";
import {
  LanguageClient,
  LanguageClientOptions,
  ServerOptions,
} from "vscode-languageclient/node";

let client: LanguageClient | undefined;
let statusBar: vscode.StatusBarItem | undefined;
let activeBackend: "jvm" | "wasm" | "none" = "none";

function detectJavaMajor(javaPath: string): number {
  try {
    const out = execFileSync(javaPath, ["-version"], {
      encoding: "utf8",
      stdio: ["ignore", "pipe", "pipe"],
      timeout: 3000,
    });
    const combined = String(out ?? "");
    const m = combined.match(/version "(\d+)/);
    if (m) return parseInt(m[1], 10);
  } catch (err: unknown) {
    const stderr = (err as { stderr?: Buffer | string })?.stderr;
    if (stderr) {
      const m = String(stderr).match(/version "(\d+)/);
      if (m) return parseInt(m[1], 10);
    }
  }
  return 0;
}

function detectNodeMajor(nodePath: string): number {
  try {
    const out = execFileSync(nodePath, ["--version"], {
      encoding: "utf8",
      stdio: ["ignore", "pipe", "pipe"],
      timeout: 3000,
    });
    const m = String(out).trim().match(/^v(\d+)/);
    if (m) return parseInt(m[1], 10);
  } catch {
    // Node absent
  }
  return 0;
}

function findCliJar(configuredJar: string, workspaceRoot: string | undefined): string | null {
  const candidates: string[] = [];
  if (configuredJar && configuredJar.trim().length > 0) {
    candidates.push(configuredJar.trim());
  }
  if (process.env.BABBLE_CLI_JAR) {
    candidates.push(process.env.BABBLE_CLI_JAR);
  }
  if (workspaceRoot) {
    candidates.push(path.join(workspaceRoot, "babble-cli", "target", "babble-cli-1.0-SNAPSHOT.jar"));
    candidates.push(path.join(workspaceRoot, "..", "babble-cli", "target", "babble-cli-1.0-SNAPSHOT.jar"));
    candidates.push(path.join(workspaceRoot, "..", "..", "babble-cli", "target", "babble-cli-1.0-SNAPSHOT.jar"));
  }
  for (const c of candidates) {
    if (fs.existsSync(c)) return c;
  }
  return null;
}

function findBundledWasmRunner(context: vscode.ExtensionContext): string | null {
  const candidates = [
    path.join(context.extensionPath, "dist", "wasm", "babble-lsp-node.mjs"),
    path.resolve(context.extensionPath, "..", "..", "babble-lsp", "wasm", "babble-lsp-node.mjs"),
  ];
  for (const c of candidates) {
    if (fs.existsSync(c)) return c;
  }
  return null;
}

function resolveServerOptions(
  context: vscode.ExtensionContext,
  outputChannel: vscode.OutputChannel
): { serverOptions: ServerOptions; backend: "jvm" | "wasm" } {
  const cfg = vscode.workspace.getConfiguration("babble.lsp");
  const mode = cfg.get<"auto" | "jvm" | "wasm">("mode", "auto");
  const javaPath = cfg.get<string>("javaPath", "java");
  const cliJarCfg = cfg.get<string>("cliJarPath", "");
  const nodePath = cfg.get<string>("nodePath", "node");
  const extraSearchPaths = cfg.get<string[]>("extraSearchPaths", []);
  const debounceMs = cfg.get<number>("debounceMs", 80);

  const workspaceRoot = vscode.workspace.workspaceFolders?.[0]?.uri.fsPath;
  const cliJar = findCliJar(cliJarCfg, workspaceRoot);
  const wasmRunner = findBundledWasmRunner(context);

  const tryJvm = mode === "jvm" || mode === "auto";
  if (tryJvm && cliJar) {
    const javaMajor = detectJavaMajor(javaPath);
    if (javaMajor >= 25 || mode === "jvm") {
      const args: string[] = ["-jar", cliJar, "-lsp", "--debounce-ms", String(debounceMs)];
      if (workspaceRoot) {
        args.push("--root", workspaceRoot);
      }
      for (const sp of extraSearchPaths) {
        args.push("-I", sp);
      }
      outputChannel.appendLine(`[babble-lsp] Starting JVM backend: ${javaPath} ${args.join(" ")}`);
      return {
        backend: "jvm",
        serverOptions: {
          command: javaPath,
          args,
        },
      };
    }
    outputChannel.appendLine(
      `[babble-lsp] Java ${javaMajor || "unknown"} < 25 detected; falling back to WasmGC backend.`
    );
  }

  if (mode === "jvm") {
    throw new Error(
      "babble.lsp.mode is 'jvm', but babble-cli-1.0-SNAPSHOT.jar was not found. " +
        "Build with 'mvn -B install -DskipTests' or set babble.lsp.cliJarPath."
    );
  }

  if (!wasmRunner) {
    throw new Error(
      "Could not locate babble-lsp-node.mjs for WasmGC mode. Run 'npm run build' in editors/vscode."
    );
  }

  const nodeMajor = detectNodeMajor(nodePath);
  if (nodeMajor > 0 && nodeMajor < 24) {
    outputChannel.appendLine(
      `[babble-lsp] Warning: Node ${nodeMajor} detected; Node 24+ is recommended for WasmGC.`
    );
  }

  const wasmArgs: string[] = ["--experimental-wasm-exnref", wasmRunner];
  if (workspaceRoot) {
    wasmArgs.push("--root", workspaceRoot);
  }
  for (const sp of extraSearchPaths) {
    wasmArgs.push("-I", sp);
  }
  outputChannel.appendLine(`[babble-lsp] Starting WasmGC backend: ${nodePath} ${wasmArgs.join(" ")}`);
  return {
    backend: "wasm",
    serverOptions: {
      command: nodePath,
      args: wasmArgs,
    },
  };
}

async function startClient(
  context: vscode.ExtensionContext,
  outputChannel: vscode.OutputChannel
): Promise<void> {
  if (client) {
    await client.stop();
    client = undefined;
  }

  const { serverOptions, backend } = resolveServerOptions(context, outputChannel);
  activeBackend = backend;

  const clientOptions: LanguageClientOptions = {
    documentSelector: [{ scheme: "file", language: "babble" }],
    synchronize: {
      fileEvents: vscode.workspace.createFileSystemWatcher("**/*.ba"),
    },
    outputChannel,
  };

  client = new LanguageClient("babble-lsp", "Babble Language Server", serverOptions, clientOptions);
  await client.start();

  if (statusBar) {
    statusBar.text =
      backend === "jvm" ? "$(beaker) Babble LSP (JVM)" : "$(globe) Babble LSP (WasmGC)";
    statusBar.tooltip =
      backend === "jvm"
        ? "Babble Language Server running on JVM with full babble-core oracle"
        : "Babble Language Server running on zero-JVM WebAssembly 3.0 (WasmGC)";
    statusBar.show();
  }
}

export async function activate(context: vscode.ExtensionContext): Promise<void> {
  const outputChannel = vscode.window.createOutputChannel("Babble Language Server");
  statusBar = vscode.window.createStatusBarItem(vscode.StatusBarAlignment.Right, 100);
  statusBar.command = "babble.restartServer";
  context.subscriptions.push(outputChannel, statusBar);

  context.subscriptions.push(
    vscode.workspace.registerTextDocumentContentProvider("babble-std", {
      async provideTextDocumentContent(uri: vscode.Uri): Promise<string> {
        if (!client) return "";
        try {
          const res = await client.sendRequest<{ content?: string | null }>(
            "babble/readVirtualFile",
            { uri: uri.toString() }
          );
          return res?.content ?? "";
        } catch {
          return "";
        }
      },
    }),
    vscode.workspace.registerTextDocumentContentProvider("babble-explain", {
      async provideTextDocumentContent(uri: vscode.Uri): Promise<string> {
        if (!client) return "";
        const code = (uri.authority || uri.path.replace(/^\/+/, "")).trim().toUpperCase();
        try {
          const res = await client.sendRequest<{ markdown?: string | null }>("babble/explain", {
            code,
          });
          return res?.markdown ?? `No documentation found for diagnostic code ${code}.`;
        } catch {
          return `No documentation found for diagnostic code ${code}.`;
        }
      },
    }),
    vscode.commands.registerCommand("babble.restartServer", async () => {
      try {
        await startClient(context, outputChannel);
        vscode.window.showInformationMessage(
          `Babble Language Server restarted (${activeBackend.toUpperCase()}).`
        );
      } catch (err) {
        vscode.window.showErrorMessage(`Babble LSP restart failed: ${String(err)}`);
      }
    }),
    vscode.commands.registerCommand("babble.reloadClasspath", async () => {
      if (!client) {
        vscode.window.showWarningMessage("Babble Language Server is not running.");
        return;
      }
      try {
        const res = await client.sendRequest<{ reloaded?: boolean; entries?: number }>(
          "babble/reloadClasspath",
          {}
        );
        vscode.window.showInformationMessage(
          res?.reloaded
            ? `Babble Maven classpath reloaded (${res.entries ?? 0} entries).`
            : "Babble Maven classpath reload is only available in JVM mode."
        );
      } catch (err) {
        vscode.window.showErrorMessage(`Reload classpath failed: ${String(err)}`);
      }
    }),
    vscode.commands.registerCommand("babble.explainDiagnostic", async (argCode?: string) => {
      const rawCode =
        typeof argCode === "string" && argCode.trim().length > 0
          ? argCode
          : await vscode.window.showInputBox({
              prompt: "Enter a Babble diagnostic code (e.g. E0201, W0003)",
              placeHolder: "E0201",
            });
      if (!rawCode) return;
      const code = rawCode.trim().toUpperCase();
      if (client) {
        try {
          const res = await client.sendRequest<{ markdown?: string | null }>("babble/explain", {
            code,
          });
          if (res?.markdown) {
            const doc = await vscode.workspace.openTextDocument({
              language: "markdown",
              content: res.markdown,
            });
            await vscode.window.showTextDocument(doc, { preview: true });
            return;
          }
        } catch {
          // Fall through to output channel hint
        }
      }
      outputChannel.show(true);
      outputChannel.appendLine(`--- Explain ${code} ---`);
      outputChannel.appendLine(`No offline explanation found for ${code}.`);
    }),
    vscode.commands.registerCommand(
      "babble.runTestSuite",
      async (fileUri?: string, _suiteName?: string) => {
        const cfg = vscode.workspace.getConfiguration("babble.lsp");
        const javaPath = cfg.get<string>("javaPath", "java");
        const workspaceRoot = vscode.workspace.workspaceFolders?.[0]?.uri.fsPath;
        const cliJar = findCliJar(cfg.get<string>("cliJarPath", ""), workspaceRoot);
        if (!cliJar) {
          vscode.window.showWarningMessage("babble-cli JAR not found; build the project first.");
          return;
        }
        const filePath = fileUri ? vscode.Uri.parse(fileUri).fsPath : "";
        const term = vscode.window.createTerminal("Babble Tests");
        term.show(true);
        term.sendText(`"${javaPath}" -jar "${cliJar}" -test "${filePath}"`);
      }
    ),
    vscode.commands.registerCommand(
      "babble.runTest",
      async (fileUri?: string, testName?: string) => {
        const cfg = vscode.workspace.getConfiguration("babble.lsp");
        const javaPath = cfg.get<string>("javaPath", "java");
        const workspaceRoot = vscode.workspace.workspaceFolders?.[0]?.uri.fsPath;
        const cliJar = findCliJar(cfg.get<string>("cliJarPath", ""), workspaceRoot);
        if (!cliJar) {
          vscode.window.showWarningMessage("babble-cli JAR not found; build the project first.");
          return;
        }
        const filePath = fileUri ? vscode.Uri.parse(fileUri).fsPath : "";
        const filterArg = testName ? ` --filter "${testName}"` : "";
        const term = vscode.window.createTerminal("Babble Tests");
        term.show(true);
        term.sendText(`"${javaPath}" -jar "${cliJar}" -test${filterArg} "${filePath}"`);
      }
    )
  );

  try {
    await startClient(context, outputChannel);
  } catch (err) {
    outputChannel.appendLine(`[babble-lsp] Activation error: ${String(err)}`);
    vscode.window.showErrorMessage(`Failed to start Babble Language Server: ${String(err)}`);
  }
}

export async function deactivate(): Promise<void> {
  if (client) {
    await client.stop();
    client = undefined;
  }
}
