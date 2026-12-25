// Babble VS Code for Web (`vscode.dev` / GitHub.dev) extension (BIP086-D10).
// Runs pure-Babble `babble-lsp.wasm` (WasmGC) directly inside a browser Web Worker.

import * as vscode from "vscode";
import { LanguageClientOptions } from "vscode-languageclient";
import { LanguageClient } from "vscode-languageclient/browser";

let client: LanguageClient | undefined;
let worker: Worker | undefined;

async function syncWorkspaceFilesToWorker(targetWorker: Worker): Promise<void> {
  try {
    const uris = await vscode.workspace.findFiles("**/*.ba", "**/{target,node_modules,.git}/**", 500);
    const decoder = new TextDecoder("utf-8");
    for (const uri of uris) {
      try {
        const raw = await vscode.workspace.fs.readFile(uri);
        targetWorker.postMessage({
          __babbleLspControl: "setVirtualFile",
          path: uri.path,
          content: decoder.decode(raw),
        });
      } catch {
        // Ignore unreadable virtual file
      }
    }
  } catch {
    // Workspace findFiles unavailable in single-file web mode
  }
}

export async function activate(context: vscode.ExtensionContext): Promise<void> {
  const outputChannel = vscode.window.createOutputChannel("Babble Language Server (Web)");
  context.subscriptions.push(outputChannel);

  const workerUri = vscode.Uri.joinPath(
    context.extensionUri,
    "dist",
    "wasm",
    "babble-lsp-worker.mjs"
  );
  worker = new Worker(workerUri.toString(true), { type: "module" });

  const folder = vscode.workspace.workspaceFolders?.[0];
  if (folder) {
    worker.postMessage({
      __babbleLspControl: "setWorkspaceRoot",
      root: folder.uri.path,
    });
  }
  await syncWorkspaceFilesToWorker(worker);

  const clientOptions: LanguageClientOptions = {
    documentSelector: [{ language: "babble" }],
    outputChannel,
  };

  client = new LanguageClient("babble-lsp-web", "Babble Language Server (WasmGC)", clientOptions, worker);
  await client.start();

  const watcher = vscode.workspace.createFileSystemWatcher("**/*.ba");
  const decoder = new TextDecoder("utf-8");
  const pushUri = async (uri: vscode.Uri) => {
    if (!worker) return;
    try {
      const raw = await vscode.workspace.fs.readFile(uri);
      worker.postMessage({
        __babbleLspControl: "setVirtualFile",
        path: uri.path,
        content: decoder.decode(raw),
      });
    } catch {
      // Ignore
    }
  };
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
    watcher,
    watcher.onDidChange(pushUri),
    watcher.onDidCreate(pushUri),
    watcher.onDidDelete((uri) => {
      worker?.postMessage({
        __babbleLspControl: "setVirtualFile",
        path: uri.path,
        content: null,
      });
    }),
    vscode.commands.registerCommand("babble.explainDiagnostic", async (argCode?: string) => {
      const rawCode =
        typeof argCode === "string" && argCode.trim().length > 0
          ? argCode
          : await vscode.window.showInputBox({
              prompt: "Enter a Babble diagnostic code (e.g. E0201, W0003)",
              placeHolder: "E0201",
            });
      if (!rawCode || !client) return;
      const code = rawCode.trim().toUpperCase();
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
        }
      } catch {
        // Ignore
      }
    }),
    vscode.commands.registerCommand("babble.restartServer", async () => {
      await deactivate();
      await activate(context);
    })
  );
}

export async function deactivate(): Promise<void> {
  if (client) {
    await client.stop();
    client = undefined;
  }
  if (worker) {
    worker.terminate();
    worker = undefined;
  }
}
