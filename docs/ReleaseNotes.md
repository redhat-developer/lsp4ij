# LSP4IJ release notes

The notes of each release of LSP4IJ, as the change notes of the plugin on JetBrains Marketplace gave them, newest first. The change notes of the plugin keep only its latest releases, in short, and link here.

The [GitHub releases](https://github.com/redhat-developer/lsp4ij/releases) of LSP4IJ list the commits of each release. 0.30.0 has no GitHub release of its own: the [release of 0.30.1](https://github.com/redhat-developer/lsp4ij/releases/tag/0.30.1), the same code, lists its commits. The patch releases 0.18.1 and 0.20.2 had no notes of their own: their [0.18.1](https://github.com/redhat-developer/lsp4ij/releases/tag/0.18.1) and [0.20.2](https://github.com/redhat-developer/lsp4ij/releases/tag/0.20.2) GitHub releases list their commits.

## 0.31.2

- DAP: when the debug adapter answers a `stackTrace` request with an error, the Frames view shows it, rather than loading on, and a stop suspends the session all the same, rather than leaving it shown as running ([#2836](https://github.com/redhat-developer/lsp4ij/issues/2836))
- DAP: with a debug adapter that supports delayed stack trace loading, a stop asks for the first 20 frames, and the Frames view loads the next pages, rather than every frame of a deep stack being loaded before the session suspends ([#2837](https://github.com/redhat-developer/lsp4ij/issues/2837))
- DAP: Stop, or Cancel while a debug session still starts, waits up to 5 seconds, rather than 2, for a debug adapter which LSP4IJ started to answer `disconnect` or `terminate`, so that an adapter which needs that long to interrupt its start is no longer cut off while it cleans up and reported with a `TimeoutException`. This applies to each end of a session, also when the program ends by itself: with an adapter which never answers, it takes 5 seconds rather than 2. A missing answer names the request, and a `launch` which fails because of the Stop is no longer shown as an error ([#2934](https://github.com/redhat-developer/lsp4ij/issues/2934))
- DAP: `Disconnect`, which the IDE offers next to `Terminate` when it exits, or closes the tab of a session, while a debug session runs, ends the session as Stop does, rather than closing the connection without a `disconnect` request and leaving a debug adapter which doesn't exit by itself running. For a program which the session launched, this mostly ends the program too, and the IDE waits for the debug adapter before it exits, up to 16 seconds for one which doesn't react, with a dialog which can kill it ([#2934](https://github.com/redhat-developer/lsp4ij/issues/2934))
- DAP: when a debug adapter doesn't end and its process tree is killed, a program which was already running and which the adapter attached to isn't killed with it on macOS ([#2934](https://github.com/redhat-developer/lsp4ij/issues/2934))
- DAP: the IDE no longer freezes when a breakpoint is added while the answer of the debug adapter for an earlier one arrives, as with two line breakpoints which are toggled right after each other, or while a debug session ends ([#2917](https://github.com/redhat-developer/lsp4ij/issues/2917))
- The messages which named a debug adapter, a debug configuration, a file or an input in double quotes, as the checks of a DAP run configuration, quote it in single quotes, as LSP4IJ's other messages do, and the Chinese messages in Chinese quotes ([#2830](https://github.com/redhat-developer/lsp4ij/issues/2830))
- The asset pattern of a [GitHub download](https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md#github-asset-download) in an installer takes only `*` as a wildcard, as the installer docs say: another character which means something in a regular expression, such as `[`, `(`, `+` or `?`, stands for itself, rather than failing the lookup or matching other names. No template of LSP4IJ has such a character
- An install which is cancelled while it looks up the latest release of a GitHub download ends as cancelled, as a cancelled Maven lookup already did, rather than going on with the `url` of the download
- The notification which says how the installation of a language server ended, failed or not, has `Show Installer Output`, which shows what the installation printed in a window over the one it was started from, as over the Settings dialog after `Install if Needed` or `Reinstall`, whether or not the LSP console ever showed the language server ([#2772](https://github.com/redhat-developer/lsp4ij/issues/2772))
- Opening the settings page `Language Servers (LSP4IJ)` no longer loads the templates of LSP4IJ on the UI thread, which held up the Settings dialog, and which IntelliJ reported as an error ([#2895](https://github.com/redhat-developer/lsp4ij/issues/2895))
- For plugin developers: `LanguageServerManager#getLanguageServers(PsiFile, Predicate, Predicate)`, which gives the language servers of a file with the file connected, for a feature that a plugin implements itself, is stable: it is no longer `@ApiStatus.Experimental`, and LSP4IJ keeps it compatible (see the [developer guide](https://github.com/redhat-developer/lsp4ij/blob/main/docs/DeveloperGuide.md#get-the-language-servers-of-a-file))
- When the GitHub API gives no releases, as at its [rate limit](https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md#github-api-rate-limit), or behind a proxy which lets only github.com through, a [GitHub download](https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md#github-asset-download) whose asset name has no version, so whose `asset` has no `*`, gets the asset of the latest release from GitHub without the API, at `releases/latest/download`, rather than its fixed `url`, which may be older. The installers of 12 templates download so: CodeLLDB, Clojure LSP, EmmyLua Debug Adapter, Harper, Luau, netcoredbg, OmniSharp, Rust Language Server, Rust Intelligence, SysML v2, WGSL Analyzer and ZLS. Those of CodeLLDB, Clojure LSP, Harper, Luau and WGSL Analyzer have no fixed `url`, and failed at the rate limit. The notification says that the GitHub API gave no releases, and why
- When the GitHub API gives no release, as when its [rate limit](https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md#github-api-rate-limit) is reached, the installers of the Erlang Language Platform (ELP), Lua Language Server (LuaLS), Rust Language Server, Rust Intelligence, SysML v2 Language Server and Zig Language Server (ZLS) templates download their latest releases, 2026-12-14, 3.19.4, 2026-12-21, 0.5.2, 0.14.1 and 0.17.1, rather than older ones. A language server created from one of these templates from now on gets them, while one created before keeps its fallbacks, as this change offers no template update
- Installers: LSP4IJ keeps the release that a GitHub or Maven download of an installer installed, and, at most once a day when the language server or a debug session starts, says when a newer one is available: `Update available: 0.17.1` on the language server in the LSP Consoles view, and `Update available: 0.17.1 (installed: 0.17.0)` in the `Installer` tab, with a `Reinstall` link. A download of a fixed `url` shows no update, and the check says nothing when the GitHub API gives no release. See [When the installer runs](https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md#when-the-installer-runs)
- The installers of the language servers which npm installs, as those of TypeScript, Vue.js, CSS and ESLint, create a `package.json` in the folder of the server with `npm init`, and run `npm install` there, rather than in its `node_modules` folder, so that an update with npm 6 works too, and they install into that folder also when a folder above it is an npm workspace. The servers stay in the same folders, and a language server created before keeps its installer until it takes the update of its template. In an [installer of your own](https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md#task-exec), an `exec` whose `workingDir` is a `node_modules` folder no longer runs at the same time as one in the folder above it, and an installation which waited for another one, which installed the server, skips all its commands in that folder, rather than the first one only ([#2870](https://github.com/redhat-developer/lsp4ij/issues/2870))
- The Vue.js Language Server template installs version 2 of `@vue/language-server`, with TypeScript 6: with version 3, which needs a TypeScript server that LSP4IJ doesn't connect it to, a `.vue` file had no hover and no errors. For a language server created before, take the update of its template, which a notification offers, and then click `Reinstall` ([#2872](https://github.com/redhat-developer/lsp4ij/issues/2872))
- The Astro Language Server template installs TypeScript 6. An install from July to October 2026 got TypeScript 7, which no longer has the file that the language server loads, so the server fails to start, also after a `Reinstall`. To repair it, take the update of its template, which a notification offers, and then click `Reinstall` ([#2892](https://github.com/redhat-developer/lsp4ij/issues/2892))
- `Reinstall` of a language server which npm installs, as those of TypeScript, Astro, Svelte, CSS, ESLint, Stylelint, basedpyright, EO and Candor, installs its latest version also when that is a new major version, rather than staying at the major version of the first install without saying so. A language server created before gets it with the update of its template, which a notification offers ([#2873](https://github.com/redhat-developer/lsp4ij/issues/2873))
- `Show changes` of the update of a template, for a language server or a debug adapter created before LSP4IJ 0.31.0, shows the whole new installer of the template, rather than its new steps mixed into the old installer, where they never ran, so that `Reinstall` still ran the old command ([#2894](https://github.com/redhat-developer/lsp4ij/issues/2894))
- `Import...`, `Import template...`, `Export`, the browse button of the `Working directory` of a language server and `Open file...` of its `Workspace Folders` tab open IntelliJ's own file chooser on every operating system, as those of the debug adapters do, rather than the native dialog of macOS and Windows ([#2771](https://github.com/redhat-developer/lsp4ij/issues/2771))
- DAP: `Export selected Debug Adapter Server(s)` and `Export All`, in the toolbar of the DAP settings, write user-defined debug adapters to a zip, with a folder for each which `Import...` reads back, as the language servers are exported: `template.json` without id, the debug configurations and `installer.json`, with the paths of the user's home as `$USER_HOME$`. See [Exporting debug adapters](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#exporting-debug-adapters) ([#2858](https://github.com/redhat-developer/lsp4ij/issues/2858))
- DAP: `Import...` of a folder whose `template.json` names a `defaultLaunchConfiguration` or `defaultAttachConfiguration` puts that debug configuration first of its debug mode, as the folder of a debug adapter of a project does, rather than the first by the names of the files, and the dialog warns of one which names no file ([#2858](https://github.com/redhat-developer/lsp4ij/issues/2858))
- DAP: `Import...` links a debug adapter whose installer is the one of a template to that template at once, as the IDE did only once it was restarted ([#2858](https://github.com/redhat-developer/lsp4ij/issues/2858))
- DAP: `Show Installer Tab`, in the notification of an installation of a debug adapter which failed, brings the debug session to the front in IntelliJ 2026.1 and later too, also one which was started with Run, rather than doing nothing and reporting an IDE error ([#2916](https://github.com/redhat-developer/lsp4ij/issues/2916))
- A failed export of language servers or debug adapters names the zip which was chosen and why it failed, rather than a temporary file without a reason ([#2858](https://github.com/redhat-developer/lsp4ij/issues/2858))
- Signature help: an active parameter which the language server gives as `null` (LSP 3.18 `noActiveParameterSupport`, which LSP4IJ now declares), as when the argument at the caret matches no parameter, highlights no parameter, rather than the first one. For plugin developers: the `activeParameter` of such a `SignatureHelp` or `SignatureInformation` is -1 ([#2469](https://github.com/redhat-developer/lsp4ij/issues/2469))
- Go to Symbol and Go to Class show the `containerName` of a workspace symbol before the path of its file, as `put HashMap (src/HashMap.java)`, rather than only the path, which didn't tell apart symbols of one name ([#2842](https://github.com/redhat-developer/lsp4ij/issues/2842))
- For plugin developers: the DAP API is stable: `DebugAdapterDescriptorFactory` and `DefaultDebugAdapterDescriptor` are no longer `@ApiStatus.Experimental`. `DebugAdapterDescriptor#createDisassemblyBreakpointHandler` and the new `DAPClient#isSupportsClipboardContext` stay experimental, `DebugAdapterDescriptor.getServerPort` and the settings page of a debug adapter (`DebugAdapterServerPanel`) are internal, the trace of a factory (`getServerTrace` and `setServerTrace`) is deprecated for removal, and `DEFAULT_LAUNCH_CONFIGURATIONS` can no longer be changed ([DAP developer guide](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/DeveloperGuide.md), [#2750](https://github.com/redhat-developer/lsp4ij/issues/2750))
- For plugin developers: `LSPInlineCompletionFeature`, with `LSPClientFeatures#getInlineCompletionFeature` and `setInlineCompletionFeature`, and `LSPCodeActionFeature#getDocumentation` are stable: they are no longer `@ApiStatus.Experimental`, as LSP 3.18, which they are for, is final ([#2751](https://github.com/redhat-developer/lsp4ij/issues/2751))
- Go to Symbol and Go to Class list each workspace symbol once, rather than once per symbol of its name, as several methods `put` made each listed as many times
- A qualified Go to Symbol or Go to Class query, as `Point.distance`, is matched against the `containerName` of a workspace symbol, rather than against the path of its file, which hid the language server's answer unless the path named the container. For a symbol without a container, as before, Go to Symbol matches the query against its path, and Go to Class against its name only ([#2843](https://github.com/redhat-developer/lsp4ij/issues/2843))
- The client configuration of a user-defined language server turns its symbols off in `Go to Symbol`, `Go to Class` and `Search Everywhere` with `"workspaceSymbol": {"enabled": false}`, as when another plugin already lists the symbols of the language, for example the Scala plugin next to Metals ([#2203](https://github.com/redhat-developer/lsp4ij/issues/2203))
- The settings page of the language servers and the LSP Consoles have the same setup actions: `New Language Server...` with the `+` icon, `Delete Server`, or `Delete Servers` with several selected, which asks first for a language server of the IDE too, as it does for one of the project, and `Reinstall` with the arrows, which tell it from `Install if Needed`, in the same order. The LSP Consoles have `Export All` with nothing selected, and their `Delete Server` removes a language server of the project with its folder, rather than until the next load of `.lsp4ij`. Removing a debug adapter of the IDE in its settings asks first too ([#2765](https://github.com/redhat-developer/lsp4ij/issues/2765))
- `Copy to Project`, `Move to Project` and `Move to IDE`, in the context menu of the list of the language servers and of the debug adapters, have an icon, which tells a copy from a move, and, in IntelliJ 2026.2 and later, a tooltip which says what they do, or why they are disabled ([#2864](https://github.com/redhat-developer/lsp4ij/issues/2864))
- DAP: with a debug adapter that supports the clipboard context of `evaluate` (`supportsClipboardContext`), Copy Value and Compare Value with Clipboard copy the value which the debug adapter gives for the clipboard, as VS Code does, rather than the value as the Variables view shows it, which may be shortened ([#2838](https://github.com/redhat-developer/lsp4ij/issues/2838))
- The search of `Choose template...`, in the New Language Server and the New Debug Adapter Server dialogs, also finds a template by its id, and by the languages, file types and file name patterns of its mappings, rather than by its name only: `swift` finds SourceKit-LSP, `python` basedpyright and `rust` CodeLLDB ([#2761](https://github.com/redhat-developer/lsp4ij/issues/2761))
- The `Choose template...` popup of a language server and of a debug adapter shows each template in columns, its languages, the name of its server and its id, sorted by the languages, so that the two C# language servers stand together, with a tooltip which has its name and its description, and a table of its languages, its files and how it is installed, and says at its bottom that typing searches, and how many templates the search finds. A template says them with `language`, `type` and `description` in its `template.json`; one without `language` shows its name and its id, as before ([#2762](https://github.com/redhat-developer/lsp4ij/issues/2762)). The search shows first the templates whose first language is what is typed, then those which have it among their languages, then those of whose languages it finds a part, then those whose server, name or id it finds, and last those which it finds only by their mappings; a row whose columns don't show what the search matched shows it, as the name of OmniSharp for `css` or `*.swift`, shortened with … in a narrow popup; Enter chooses the first one: `swift` and Enter choose SourceKit-LSP rather than Harper, whose language is English grammar checker ([#2875](https://github.com/redhat-developer/lsp4ij/issues/2875))
- The tooltip of a template in the `Choose template...` popup highlights what the search matched, and shows the files which it matched first, as `*.swift` of Harper, and the search `c++` highlights `C++` in `C, C++, CUDA`, rather than `C` and `++` ([#2887](https://github.com/redhat-developer/lsp4ij/issues/2887))
- The `Installer` tab, and the editor of any `installer.json`, complete and validate the format which LSP4IJ loads: `check`, `run` and `start`, the nine tasks of LSP4IJ and their keys, rather than an older format with `steps`, which LSP4IJ doesn't read ([#2816](https://github.com/redhat-developer/lsp4ij/issues/2816))
- Installers: an installer without `serverDist` whose `id` ends with a period, as `my-server.`, or is a name which Windows reserves for a device, also with an extension, as `con` or `nul.server`, gets no default `${serverDist}`, on every operating system, rather than a folder which Windows can't make, or makes as the folder of another `id`, as `my-server`. No template of LSP4IJ has such an `id` ([#2871](https://github.com/redhat-developer/lsp4ij/issues/2871))
- A task of an installer whose path has a property which the installer doesn't have, as a mistyped `${serverDst}`, or `${serverDist}` in an installer without an `id`, fails and names the property, rather than installing into a folder with that name and saying that the installation completed successfully ([#2868](https://github.com/redhat-developer/lsp4ij/issues/2868)). So does an `exec` or a `configureServer` whose command has a [property of LSP4IJ](https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md#properties) which the installer doesn't have, as a `checkRuntime` already did, now also for `${serverDist}`, and `configureServer` then keeps the command of the server ([#2869](https://github.com/redhat-developer/lsp4ij/issues/2869)). The value of a property of an installer can have other properties, whatever their names
- The tree of the language servers in the LSP Consoles view scrolls when its rows are higher than the view, as with several language servers expanded, so that the last rows can be reached ([#2881](https://github.com/redhat-developer/lsp4ij/issues/2881))
- Closing the settings after a click on a server in the list of the language servers or of the debug adapters no longer logs a `NullPointerException` ([#2878](https://github.com/redhat-developer/lsp4ij/issues/2878))
- DAP: a debug run whose debug adapter isn't installed, and whose installer asks before it installs it, as those of Ruby Debug, Go Delve and debugpy do, ends as the question shows, rather than waiting for the answer with the Run button spinning and no Stop button. Its console says that the debug session doesn't start, with `Install and debug again`, which installs the debug adapter as `Install` in the question does, and once `Install` installed it, the debug configuration starts again. `Not now` shows no second balloon ([#2866](https://github.com/redhat-developer/lsp4ij/issues/2866))
- The question before an installer with `"scope": "global"` installs its server has the question as its title, as `Install Ruby Debug?`, rather than `Ruby Debug needs to be installed`, with `Install it?` at the end of its text, which a collapsed balloon cut off ([#2866](https://github.com/redhat-developer/lsp4ij/issues/2866))
- `Check Installation`, in the `Installer` tab of a language server or a debug adapter, says that the server is installed, or that its check failed, rather than that an installation completed successfully or failed ([#2888](https://github.com/redhat-developer/lsp4ij/issues/2888))
- Inline completion: a suggestion which replaces a text that goes on after the caret is inserted right, as `foo(a, b)` in place of `foo()`, which gave `foo()a, b)`, and one which doesn't go with the text before the caret, as `console.log()` for `conole.`, is no longer shown ([#2903](https://github.com/redhat-developer/lsp4ij/issues/2903))
- Inline completion: a suggestion which is a snippet (LSP 3.18) is shown with its placeholders, and starts as a live template once it is accepted, as a completion item does, rather than being shown and inserted as its source, as `log(${1:value})$0` ([#2904](https://github.com/redhat-developer/lsp4ij/issues/2904))
- Inline completion: the `command` of a suggestion runs once the suggestion is accepted, as the Copilot language server needs to know that it was ([#2905](https://github.com/redhat-developer/lsp4ij/issues/2905))
- Completion: Tab after the last tab stop of a snippet without `$0` goes to the end of the snippet, as LSP specifies, as after the `)` of `log(${1:value})`, rather than staying before it, and a snippet which has only a variable, as `$TM_FILENAME`, leaves the caret after it, rather than before it ([#2907](https://github.com/redhat-developer/lsp4ij/issues/2907))
- Snippets of completion items and of code actions: a `$` which starts no complete tab stop, placeholder, choice or variable is inserted as text, as VS Code does, also when the snippet is cut off in one, as `cost 5$` or `log(${1`, rather than failing, and the name of a variable ends where LSP says, so that `($TM_FILENAME)` gives the name of the file ([#2908](https://github.com/redhat-developer/lsp4ij/issues/2908))
- A file is formatted by its language server also while the IDE indexes, as by `Actions on Save | Reformat code` for a file which is saved right after files were added or changed, rather than staying as it is, without a message ([#2914](https://github.com/redhat-developer/lsp4ij/issues/2914))

See the full list of changes in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/38?closed=1).

## 0.31.1

- **Language servers and debug adapters of a project**: a project can share user-defined language servers and debug adapters with everybody who uses it, each in a folder of `.lsp4ij/lsp` or `.lsp4ij/dap` which is committed with the project ([language servers](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserDefinedLanguageServer.md#language-servers-of-the-project), [debug adapters](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#debug-adapters-of-the-project)). Store in: This project, in the New Language Server and New Debug Adapter Server dialogs, creates one. The settings of a project which shares servers list them and those of the IDE in two groups, This project and This IDE, and in its project a server of the project replaces the IDE's server with the same id. Copy to Project, Move to Project and Move to IDE, in the context menu of the list, keep the id, so that settings and run configurations still find the server, and Remove deletes the folder of a server of the project
- A trusted project loads the servers of its `.lsp4ij` when it opens. An untrusted project runs none of them: a notification, and the settings, say how many wait, with Trust Project…, which loads them. A pull, or an edit saved in the IDE, which adds, changes or removes a folder loads once the IDE sees it: a changed server is updated in place, keeping its run configurations and the values of this machine, and restarts only if what it starts with changed, while a change of its configuration alone is sent with `workspace/didChangeConfiguration`. Once the project is trusted, LSP4IJ asks nothing more after a pull, as for the build scripts which a pull brings, so review the changes of `.lsp4ij` as those of the build. A folder which can't be read, as one with merge conflict markers, is told, with its file, and doesn't keep the others from loading, and a copy of a folder with the same id is told, with Write New Id
- The command and the working directory of a server of the project, and the installer, configuration, initialization options, experimental capabilities and debug configurations which Copy to Project and Move to Project write, have the paths of the user's home and of the project as `$USER_HOME$` and `$PROJECT_DIR$`, which each machine reads as its own. In a JSON file, only the values are written so, not the names, as LSP4IJ expands the macros of the values only: a path which is a name, as a key of the `sourceMap` of CodeLLDB, stays as it is, so review a copied folder before you commit it. The values of inputs, the environment variables, and a command which an installer set but the folder can't take, stay on each machine. The workspace file of the project, `.idea/workspace.xml`, which isn't committed, keeps them: the environment variables of each server, and for a language server also the values of its inputs, the command which its installer set, and whether the installer ran. So they come back when the project opens again, and when a checkout brings a folder back. The settings page of a server of the project edits its environment variables, and Copy to Project, Move to Project and Move to IDE take them along
- **Template updates**: a language server or a debug adapter created from a template is told when a later LSP4IJ release improves its template, once per start of the IDE, with Show changes, which merges each changed value in IntelliJ's three-way merge window, Apply, which takes the changes of the template, keeps the user's own, and opens the merge window only for a value which both changed, and Ignore this version ([language servers](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserGuide.md#template-updates), [debug adapters](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#template-updates)). The command, the working directory and the environment variables, which have the user's own paths, aren't updated, and a server created before 0.31.0, which doesn't know the values it took from its template, gets Show changes without Apply. A server of a project is told in its project, after each load of `.lsp4ij`, and its update and Ignore this version change its folder, which the team gets once it is committed. In 0.31.1, the updates of the C# Language Server (Roslyn), Docker buildx and Swift lldb-dap templates are the only ones told
- **Debugging (DAP)**: the DAP run configuration uses IntelliJ's [fragmented editor](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#dap-configuration-type), as Application and Gradle do: a short form with the debug adapter, the debug mode and the debug configuration, and Working directory, File, DAP parameters and Trace under Modify options, which show once added, or when the run configuration has a value for them. Before launch, Allow multiple instances and the tool window options are the platform's own, in place of the check boxes of earlier versions, and a run configuration is stored as before. A run configuration with its own DAP parameters compares them with those of its debug configuration in the diff viewer, with the link [Compare with](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#dap-parameters), which, as the line of the copy and the link which resets it, names the debug configuration and its debug adapter, where what the user takes over changes the editor, which Apply saves
- The [Server tab](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#server-tab) of a user-defined debug adapter has Transport fields, as a language server's has: Stdio, or Socket with an Auto or a Fixed port. A debug adapter stored before gets the transport which its command and ready pattern gave it, so that it runs as before, and an installer which sets a command with `${port}` switches Stdio to Socket with an Auto port. A run whose installer checks its start talks with the transport of the command which it checked
- A temporary DAP run configuration which LSP4IJ 0.30 stored, as a plugin creates one with its own command for each run, is no longer converted into a debug adapter of the settings when the project opens, and Debug '&lt;file&gt;' no longer chooses a debug adapter which the conversion of 0.31.0 made from a run configuration without one, as in 0.30
- A custom DAP template can be imported, as a custom language server template can: Import template... in the New Debug Adapter Server dialog, Import... in the debug adapter settings, and Import… in a DAP run configuration ask for the folder of a [custom template](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#custom-template), and open the dialog filled from it
- **Notebooks**: in an IDE which opens Jupyter notebooks with its notebook support, as PyCharm, or IntelliJ IDEA with the Jupyter plugin, the banner of a notebook suggests the [basedpyright template](https://github.com/redhat-developer/lsp4ij/blob/main/docs/user-defined-ls/basedpyright.md#python-files), and says that language servers check it in addition to the IDE's own checks. The language server created from the banner maps only the notebooks, `*.ipynb`, as the IDE checks Python files itself
- **Installers**: an installer which doesn't declare `serverDist` installs its server into `~/.lsp4ij/lsp/<id>` or `~/.lsp4ij/dap/<id>`, the folder of its `id`, which the [default `${serverDist}`](https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md#properties) gives, so that a copied installer installs into a folder of its own. The bundled installers use it, install into the same folders as before, and need LSP4IJ 0.31.1: after a downgrade, an earlier LSP4IJ refuses the installer of a server created from them, and LSP4IJ 0.30.2 or earlier can't install it. The servers which exist keep the installer they were created with. [`replaceTemplateCommand`](https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md#task-replacetemplatecommand) gives a language server or debug adapter of the IDE the command which the installer found also after the IDE restarted, rather than keeping the template's command, for the Camel, CodeLLDB, emmylua-dap, netcoredbg, perl-dap and vscode-js-debug templates, whose `templateCommand` uses `$USER_HOME$`
- On Windows, the installer of the [C# Language Server (Roslyn)](https://github.com/redhat-developer/lsp4ij/blob/main/docs/user-defined-ls/roslyn-language-server.md) template gives the server the command of `roslyn-language-server.cmd`, the launcher which `dotnet tool install` creates, rather than of an `.exe` which doesn't exist, so that the server starts. A server created by 0.31.0 gets it with Apply of the update of its template, then Install if Needed
- The save dialog of Export Server and Export All, in the settings and in the LSP Consoles, starts in the folder of the project, rather than where the save dialog of the system was last, as in another project, and suggests the name `lsp4ij-export-2026-12-17.zip`, with the date as ISO 8601 writes it, rather than `lsp4ij-export20261217.zip`
- The New Language Server dialog which Import... in the settings opens is as wide as its fields, as when it is opened with +, rather than narrow with a horizontal scroll bar which cut off the name, the command and the working directory. The resolved command and working directory below their fields, in the dialog and on the settings page, are shortened with an ellipsis, with the whole value in their tooltip, rather than widening the form
- A new language server gets the name of its template with a number, as `CSS Language Server (2)`, when another language server of the IDE or of the project has that name, wherever the template is loaded, as from the list of templates, with Import template... or from the banner of a file, as Import... in the settings already did; and the New Language Server dialog and the name field of the settings page refuse a name which another language server has, which the settings and the LSP Consoles couldn't tell apart
- A click on the reference count of a code lens of the [C# Language Server (Roslyn)](https://github.com/redhat-developer/lsp4ij/blob/main/docs/user-defined-ls/roslyn-language-server.md) shows the references, as Find Usages does, rather than an error that its command `roslyn.client.peekReferences` isn't supported
- The installer of the [Camel](https://github.com/redhat-developer/lsp4ij/blob/main/docs/user-defined-ls/camel-lsp-server.md) template downloads the latest release of `camel-lsp-server`, which LSP4IJ now reads from the `maven-metadata.xml` of the artifact on Maven Central, 1.38.0, rather than 1.31.0, the version which the index of search.maven.org still gave
- The debug configuration of the [Docker buildx](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/user-defined-dap/buildx-dockerfile.md) debug adapter template is named `Build Dockerfile`, rather than `undefined`, which its `Debug configuration` showed. A debug adapter created from the template of 0.31.0 gets the name with the update of its template
- On macOS, the [Swift lldb-dap](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/user-defined-dap/swift-lldb.md) debug adapter template starts `lldb-dap` with `xcrun lldb-dap`, as Xcode and its Command Line Tools don't put it in the `PATH`, and the template has an installer: its check gives a debug adapter which has the command `lldb-dap` of the earlier template the command `xcrun lldb-dap`, and says what to install when `lldb-dap` can't start. A debug adapter created from the earlier template gets the installer with the update of its template
- The per-project configuration of the IDE's language servers, in `.idea/LanguageServersSettings.xml`, writes back as `$USER_HOME$` or `$PROJECT_DIR$` only the home or the project itself, and a Windows path typed with escaped backslashes, rather than also the start of a directory beside them whose name goes on after a space or a quote, as `/Users/me old/cache`
- Added the [Rust Intelligence](https://github.com/redhat-developer/lsp4ij/blob/main/docs/user-defined-ls/rust-intelligence.md) language server template, for Rust files, whose installer downloads `ridx` and `ridx-driver` at the first start when they are missing
- Added the [Ecstasy Language Server](https://github.com/redhat-developer/lsp4ij/blob/main/docs/user-defined-ls/xtc-lsp.md) template, for Ecstasy files, `*.x`, whose installer downloads the language server of the latest XDK release, `lsp-server-all.jar`, at the first start when it is missing, and checks that Java, which starts it, is there
- An error which the IDE attributes to LSP4IJ can be sent to LSP4IJ's developers through JetBrains Marketplace, as its freezes already are: with Report to the Third-Party Plugin in the IDE's Errors dialog, once the user agrees to the privacy notice, or without the dialog when Send error reports to JetBrains automatically is on
- The links of LSP4IJ's notifications, as those of a language server's `window/showMessage`, of an installer and of the runtime checks, are buttons under the notification, rather than links in its text, as IntelliJ deprecates the listener which opened them. Only `http`, `https`, `mailto` and local `file:` links become buttons, at most 5 for a notification, and clicking one doesn't answer the prompt of an installer
- A change of the initialization options of a language server alone restarts it, as a change of its experimental capabilities does, rather than leaving it running with the options from before. The Log tab of a language server in the Language Servers window shows what it wrote to stderr, and its `window/logMessage` and `$/logTrace`, also from before the window had the node of its process, as when the window opens after the server started. In a language with its own PSI which declares `LSPTargetElementEvaluator`, Ctrl/Cmd+hover no longer underlines every word, and Go to Declaration says that there is no declaration where the language server has no definition, rather than going to the word itself. The check of the quick fixes and intentions of a language server in two editors at once no longer reports a `NullPointerException`. The Structure view shows the detail of each symbol which a language server sends, as the type of a field or the signature of a function, after its name, or what `LSPDocumentSymbolFeature#getLocationString` gives
- A file whose last editor closes while the IDE asks for its language servers, as for its folding, or while the connection of its tab waits for a language server to start, stays disconnected, rather than its language servers getting `didOpen` again after `didClose`, and keeping a file which no editor shows. The close of a file in one project no longer keeps another project which shows the same file from connecting it. A user-defined language server which stops while its workspace folder strategy is created, as after a change of its workspace folder configuration, takes the new configuration, rather than keeping the one from before until its next stop
- LSP4IJ offers inline completions only in a file whose started language server supports them, so that JetBrains' Full Line Code Completion, and the other inline completion providers of the IDE, work again in the other files, as a C# file in Rider, rather than no inline completion showing in any file
- An intention's `textDocument/codeAction` request that a language server didn't answer, as it found its content modified (`ContentModified`) or cancelled it itself, is sent again by the next check of the intentions, as after the highlighting restarts when the language server publishes new diagnostics, rather than kept as an answer without code actions until the caret moves or the text changes. It asks only that language server again, and keeps the answers of the others
- Show Context Actions (Alt+Enter) asks the language servers for the code actions of the intentions and the quick fixes at the caret with the trigger kind `Invoked`, also when the answer to an automatic request for the same range is there, rather than with `Automatic`, which every request had. The requests made as the caret moves keep `Automatic`, and a click on the light bulb sends none. A language server that doesn't answer, or answers with an error, keeps the code actions it gave before
- The forms of LSP4IJ, as the pages of a language server and of a debug adapter in the settings, their New dialogs, the editor of a DAP run configuration and the properties of a DAP breakpoint, are laid out by IntelliJ's Kotlin UI DSL, as IntelliJ 2027.1 deprecates the `FormBuilder` which laid them out. They keep their rows and their spacing, and in a narrow dialog the fields become narrower, rather than the rows losing their heights
- For plugin developers: the constructors of `LanguageServerPanel`, `InstallerPanel`, `ServerMappingsPanel`, `DebugAdapterServerPanel` and `DAPServerMappingsPanel` are internal: they take LSP4IJ's internal `FormPanelBuilder`, rather than IntelliJ's `FormBuilder`, which IntelliJ 2027.1 deprecates
- For plugin developers: `LSPClientFeatures#handleTelemetryEvent` receives the `telemetry/event` notifications of its language server, one at a time and in their order, with their payload as the JSON which the server sent (see [Telemetry events](https://github.com/redhat-developer/lsp4ij/blob/main/docs/DeveloperGuide.md#telemetry-events)); `DebugAdapterDescriptor#isGlobalEvaluationEnabled` lets a debug adapter which takes the Debug console's lines as the program's input turn Evaluate Expression off while the program runs (see [Expressions](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/DeveloperGuide.md#expressions)); `LanguageServersRegistry.getServerDefinition(Project, String)` and `getServerDefinitions(Project)` give the language servers of a project with those of the IDE and of the plugins which it doesn't replace, while `getServerDefinition(String)` and `getServerDefinitions()` still give only those of the IDE and of the plugins; `LanguageServerManager#getLanguageServers(String)` leaves out the instances which go while it waits, as their definition is removed or changed, rather than putting them first, and `LSPWorkspaceFolderFeature#getStrategy` gives every thread the same strategy; the extension point `com.redhat.devtools.lsp4ij.workspaceFolderStrategy` and its `WorkspaceFolderStrategyProvider` are deprecated for removal, as LSP4IJ never read them, for `LSPWorkspaceFolderFeature#createStrategy()`, which gives the strategy of a language server (see [Workspace folder strategies](https://github.com/redhat-developer/lsp4ij/blob/main/docs/WorkspaceFolders.md)); `DAPSettingsEditor` is deprecated, as a `DAPRunConfiguration` gets the fragmented editor unless its factory overrides `DebugAdapterDescriptorFactory#getConfigurationEditor(Project)`, which isn't deprecated, and a run configuration of a plugin's own class which extends `DAPRunConfigurationBase` needs an editor of its own (see [The editor of a run configuration](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/DeveloperGuide.md#the-editor-of-a-run-configuration)); `DebugAdapterServerView.apply()` throws `ConfigurationException`, as `LanguageServerView.apply()` does; and the DAP developer guide shows how a plugin creates [run configurations with a command for each run](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/DeveloperGuide.md#a-configuration-with-a-command-for-each-run)
- For plugin developers: the client features API, `LSPClientFeatures` with its base classes and the `LSP*Feature` classes, and the workspace folder strategies, `LSPWorkspaceFolderFeature` and `WorkspaceFolderStrategy`, with the methods of `LanguageServerFactory` and `LanguageServerManager` which take a workspace folder or give the instances of a language server, are stable: they are no longer `@ApiStatus.Experimental`, and LSP4IJ keeps them compatible. `LSPInlineCompletionFeature` and `LSPCodeActionFeature#getDocumentation`, which use LSP 3.18 drafts, `LSPClientFeatures#handleTelemetryEvent` and `LanguageServerManager#getLanguageServers(PsiFile, Predicate, Predicate)` stay experimental. The public members which only LSP4IJ calls, as the capability registries of the features, the document content provider methods of `LSPClientFeatures` and the folder tracking of `LSPWorkspaceFolderFeature`, are `@ApiStatus.Internal`, and the `strategy` field of `LSPWorkspaceFolderFeature` is private, for `getStrategy()` and `createStrategy()` (see [LSP API](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPApi.md))

See the full list of changes in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/37?closed=1).

## 0.31.0

- **LSP4IJ 0.31.0 requires IntelliJ 2025.3 or later, and Java 21.** It supports the IntelliJ releases of the last year. IntelliJ 2024.2 to 2025.2 keep LSP4IJ 0.30.3
- **Debugging (DAP)**: a DAP run configuration refers to a debug adapter of the settings instead of copying it. One page chooses the debug adapter, with Edit… and New…, and the run uses the current settings of the debug adapter for what the run configuration doesn't set itself. The DAP parameters of the chosen debug configuration show read only, with `${file}` and `${workspaceFolder}` filled in, and Edit DAP parameters gives the run configuration its own copy. The editor shows the command which starts the debug adapter, and keeps its fields together in a narrow dialog
- The DAP run configurations of earlier releases are [converted once](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#run-configurations-of-an-earlier-lsp4ij): a copy which equals its debug adapter is dropped, and one which differs uses a debug adapter of the settings with its values. **The conversion is one-way**: LSP4IJ 0.30.x still starts the command of a run configuration saved by 0.31.0, but sends empty DAP parameters, without its environment variables, its wait, its mappings, or the address and port of an attach. A run configuration stored in a shared file is left as it is, and its editor offers to move its own values to a debug adapter of the settings, and shows how they differ from the debug adapter's
- Launch and Attach are [one form](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#debug-mode), in a run configuration and in the settings of a debug adapter, with the Address and the Port of an attach under Attach. They say in a tooltip what they take, and take `${key}` as well as `$key`. The Port of an attach which connects to a running debug adapter says under it what it takes, as the Port of a language server does. A run configuration stores one debug configuration, of its debug mode, and its own DAP parameters once
- A [shared DAP run configuration](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#shared-run-configurations), and the shared settings of a language server, find a user-defined server in another IDE by its template or its name, and let the user choose when several match
- **Compare with template**: a language server or a debug adapter created from a template stores the values of its template, and its settings page compares it with the template in IntelliJ's diff viewer, and takes over the changes chosen there ([language servers](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserGuide.md#compare-with-template), [debug adapters](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#compare-with-template))
- The [Language Servers settings page](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserGuide.md#language-servers-preferences) has Import…, Export Server, Export Servers, Export All, Install if Needed, Reinstall and Copy Configured Start Command, in its toolbar and its context menu. An installer's update of the command of a language server whose page is open reaches the page, and edits which the user hasn't applied yet win over it. Installs no longer overlap, Reset shows an installer's update as one, and Apply refuses the page's edits which are invalid together with an installer's update rather than saving them. A mapping with a file type name and patterns stays one row. Dismiss in the banner which suggests a language server hides only the suggestions of its templates, and the settings page can suggest them again
- The [settings page of a user-defined debug adapter](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#installer-tab) checks and runs its installer by hand, with a console. A debug adapter without predefined launch or attach configurations shows a hint, with a link to how to provide them
- A debug adapter whose ready pattern doesn't match what it prints fails 30 seconds after its last line, with a message naming the pattern and what it printed, instead of initializing forever, and `${address}` in a ready pattern matches an IPv6 address in brackets. A run starts the command which the start check of the installer checked, also when the settings change meanwhile
- The Ruby Debug template launches the current file with rdbg, as `${file}` now works in the command of a debug adapter
- Evaluate Expression, Set Value, Set Expression and a line typed in the debug console send their requests off the UI thread, so that a debug adapter which doesn't read its input can't freeze the IDE. A stop waits for the debug adapter's answer to `disconnect` or `terminate` before it ends its process, a child session which sends `terminated` gets `disconnect`, so that stopping a vscode-js-debug attach no longer times out, and a stop as soon as the program is configured is no longer lost. A failed evaluation shows the error text of the debug adapter, and one which the debug adapter refuses while the program runs says to pause it first
- Evaluate Expression, and a line typed in the debug console, evaluate while the program runs, in the global scope of the debug adapter, as VS Code's Debug Console does: with vscode-js-debug, in the session of the process or the page. Resume, the steps, Restart and Drop Frame no longer wait on the UI thread for a request of the stop which a debug adapter that doesn't read its input blocks
- On IntelliJ 2026.2 and 2026.3, a breakpoint added during a debug session is sent to the debug adapter, rather than marked now and then as not in a debuggable file. A debug session which fails to start ends the process of its debug adapter, a child session which terminated while one below it was alive gets disconnect once that one ends, and a debug adapter which answers on 127.0.0.1 after 500 ms is still connected to
- An installer whose download falls back to its fixed URL, as when the latest release can't be looked up, warns, and the rust-analyzer, clangd, SysML, vscode-js-debug and Camel templates fall back to their latest releases. The Ada, rust-analyzer and WGSL templates start the server on the PATH until their installer gives them the one it installs, instead of a `${BASE_DIR}` which LSP4IJ never replaced
- The Mappings tab of a debug adapter is the one of a language server, and the mappings of DAP run configurations and debug adapters no longer double at each save, IntelliJ macros such as `$PROJECT_DIR$` are expanded in the Working directory, the settings page of a debug adapter scrolls, and a run configuration without a debug adapter keeps the exception breakpoints of its debug sessions. Debug from a file prefers a debug adapter which the user created, and reuses a saved run configuration of the same file written otherwise
- **Notebooks**: a language server whose `notebookDocumentSync` selects a Jupyter notebook gets it as a [notebook document](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPSupport.md#notebook-document-synchronization), no longer as a text document. The user guide explains [how to get diagnostics in notebooks](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserGuide.md#notebooks), with the new [basedpyright template](https://github.com/redhat-developer/lsp4ij/blob/main/docs/user-defined-ls/basedpyright.md) for Python files and notebooks, which installs basedpyright with npm when its command doesn't start it. In an IDE without Python support, as PhpStorm, the banner above a Python file suggests it, and the banner no longer shows in a notebook which the IDE opens as text
- The start errors of a language server show in a sticky balloon, in a notification group of their own, which the settings of `window/showMessage` no longer control. They follow the error reporting of the language server, as Disable error reporting and Report error in log set it
- At a project close, a language server gets the notifications queued before its shutdown and exit. A close or a didOpen during a stop no longer deadlocks or restarts it, it no longer keeps running after its last file closes while a feature asks for it, and a quick fix shown for a diagnostic of a stopped language server no longer starts it again. A language server removed with its definition, or disposed as its project closes, no longer stays in memory, with its client, until the project is disposed. A language server added by a plugin installed without a restart, as IJ Quarkus, connects the open files with the PSI which the IDE makes for them once it has loaded the plugin, instead of logging an invalid PSI element error for an open class file
- Go to Implementation no longer lists the word at the caret, so that a single implementation opens without a chooser, and asks at the word at the caret in a TEXT or TextMate file without semantic tokens. A code action applies the action offered for its own file, and a glob pattern with many `**/` matches a path in bounded time
- Code in the texts of LSP4IJ, such as `${port}`, `$key` and the names of LSP and DAP requests, shows in bold code, the same way in tooltips, comments, notifications and validation messages
- LSP4IJ no longer uses the internal IntelliJ APIs which the Marketplace reported for its nightlies, nor the deprecated APIs whose replacements IntelliJ 2025.3 has
- For plugin developers: `LSPDeclarativeInlayActionHandler`, `DAPDropFrameHandler` and `LSPCompletionConfidence` override the methods that IntelliJ 2025.3 calls, so that a subclass's override of their deprecated form is no longer called; `LightQuickDocHighlightingHelper` is deprecated for removal, for IntelliJ's `QuickDocHighlightingHelper`; `DocumentSymbolData.equals` compares document symbols only; a language with its own PSI declares `LSPTargetElementEvaluator` for Go to Type Declaration and Go to Implementation (see [LSP support](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPSupport.md#implementation)); the DAP run configuration of a plugin still uses the command and the DAP parameters which its options give; and `DAPServerMappingsPanel` is deprecated for removal, for `ServerMappingsPanel`

See the full list of changes in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/32?closed=1).

## 0.30.3

- **Debugging (DAP)**: a [Memory view](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#memory), which View Memory opens on a value and Go to Address on an expression or an address, shows the bytes in hexadecimal and in ASCII, marks those that changed at the next stop, and writes a byte typed in it; [Jump to Cursor](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#jump-to-cursor); and [Restart Debug Session](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#restart-debug-session) restarts the program in place when the debug adapter supports it
- The progress of a debug adapter shows as a background task, which can cancel it. The Debug console no longer shows the raw DAP messages of a debug adapter that talks over its process's stdio, folds the lines of an output group, and its structured output has a Show Value link. runInTerminal opens a Terminal window on macOS, and quotes each argument for the shell, so that the program gets it as it is
- A breakpoint can be on one location of its line, which the debug adapter gives with `breakpointLocations`, and a stop at several breakpoints logs each logpoint and stops at the one that suspends. A breakpoint that logs its stack trace, or an expression with braces, without suspending is no longer sent as a DAP logpoint, which can't log them: it stops briefly and logs what it was set to log. An attach can start the debug adapter, as the GDB, netcoredbg and edb templates do
- Set Value on a lazy variable starts from its value rather than its placeholder, and a lazy variable whose value was shown keeps showing it after Set Value
- Stopping a debug session ends its connection to a debug adapter that doesn't answer after 2 seconds, and ends it also when the session stops while it still starts, instead of leaving it open
- Debugging the current file: its run configuration gets the debug adapter's own launch configuration and installer, `${file}` without a File is the file of the selected editor, a debug adapter that exits at its start, or closes its connection before it answers `initialize`, is reported as not started, with its exit code and error output, not as "Disconnected successfully", and DAP parameters that aren't valid JSON stop the session with the parser's error instead of launching without them. The File and Working directory of a DAP run configuration open IntelliJ's file chooser, and complete a relative path from where the run resolves it, while typing
- Added the GDB (Ada, C, C++, Fortran), netcoredbg (C#, F#, Visual Basic) and emmylua\_dap (Lua) debug adapter templates. VSCode JS Debug sets breakpoints in Svelte, Vue and Astro files and launches Chrome, and its installer checks that `node` runs. The Python Debugpy, Camel, CodeLLDB, Perl and VSCode JS Debug templates start their debug adapters from where their installers put them
- **[Semantic tokens](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserGuide.md#semantic-tokens-support)** are no longer experimental: the delta and range requests, the visible range first on opening a file, the custom token types and modifiers that a language server declares (rust-analyzer's and jdtls's are colored as in VS Code), deprecated tokens struck through, the colors of the default library, and `augmentsSyntaxTokens`. The Semantic Tokens Inspector shows the language server, its legend and the data of the answer, and many tokens that weren't shown, or showed on the next line, now show where they belong
- **LSP 3.18**: Markdown diagnostic messages, code actions that a language server marks as AI-generated, the documentation of a kind of code actions as a "Learn more" entry, `refactor.move`, the tooltip of a code lens command, relative patterns in document selectors, and the `applyKind` of a completion list
- Preferred and disabled code actions, and a rename or code action asks to confirm the changes whose annotation needs confirmation. A language server can show its code lenses at the end of their line (`codeLens.position`) and limit the length of the inlay hints of a line (`inlayHint.maximumLength`)
- **Completion**: the commit characters of a language server accept the selected item and are typed after it, the items can be matched fuzzily, as in VS Code (`completion.useFuzzyMatching`), and accepting an item waits at most 250 ms for its `completionItem/resolve`, then applies the additional text edits of a later answer
- Parameter info shows the documentation of the current signature and parameter, Go to Super goes to the supertypes that the language server gives, deprecated document and workspace symbols are struck out, and Find Usages shows the references and implementations that a language server reports as partial results as they come
- The trace of a language server follows its Trace setting, with `$/setTrace`, and its `$/logTrace` shows in the LSP console. The [LSP console](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserGuide.md#lsp-console) has an Errors tab, with the error responses, error logs and exceptions of a language server, and its tabs show how many entries they have. While the trace of a language server is off, its empty Traces tab says so, with an Enable trace link. LSP4IJ sends work done tokens, so that a language server can report the progress of a request
- **Language servers**: a language server can be [disabled](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserGuide.md#disable-a-language-server) in all projects or in one, and stays so after a restart; a project's [configuration](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserGuide.md#configuration-of-a-project) of a language server is merged over its configuration for all projects; the errors of language servers are listed in the Problems window's Project Errors; and the LSP Consoles show pending idle stops, why a language server was disabled and when it started, with Enable and Start
- **Installers**: LSP4IJ asks before an installer installs a server outside LSP4IJ, as `go install`, `gem install` and `pip install` do. A template's command takes inputs (`${input:id}`) which the user or the installer fills in, and a template or an installer can say the [minimum version of LSP4IJ](https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md#a-minimum-version-of-lsp4ij) that reads it. An installer that stops at a message, as vscode-js-debug's when `node` doesn't run, keeps the debug session from starting, and the next debug run checks again, as it also does after a failed run, such as a download that failed. The Windows commands of the templates start without `cmd /C`
- **Runtime checks**: before each start of a language server or a debug session, the templates which need a runtime, as Node.js, Java, Python, Ruby, Go or .NET, check that it runs in the directory where the server starts. When it doesn't, the notification says why, with what it printed, and offers to set an installed version of the runtime for the project with mise or asdf. An installer does so with a [`start`](https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md#before-each-start) and the [`checkRuntime`](https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md#task-checkruntime) task, and the installers that looked their runtime up with `which` run it instead
- Added the C# Language Server (Roslyn) template, which LSP4IJ suggests for C# files instead of OmniSharp. The clangd and sdl-lsp installers download into `~/.lsp4ij/lsp`, and the JDT Language Server keeps the data of each project there, not in the project
- Fixed freezes: completion, semantic tokens, document links and intentions give way to a write action that waits for the lock, and the DAP steps, Pause, Drop Frame and Jump to Cursor send their requests off the UI thread
- A file that only a diff, preview or popup editor showed is closed on the language servers once that editor closes, and a request about a file that no editor shows no longer keeps it open. The diagnostics of a file that moves stay off its new place
- The undo of an edit that a language server applies is named with its label, a double-click on a keyword selects the keyword, the first Ctrl/Cmd+hover over a reference underlines it at once, and a language server's error answer to `workspace/willRenameFiles` shows in the conflicts of the rename
- A WSL file whose path has a space is found from its URI, and a language server that the IDE's WSL agent starts, whose process can't tell its PID, starts
- The IDE restarts to install or update LSP4IJ, instead of loading a second version next to the one it unloads
- A plugin which brings language servers, installed without a restart while many files are open, no longer makes the IDE report too many non-blocking read actions, and the LSP Consoles show each of its language servers once, whatever the number of open projects
- The start command in the tooltip of a language server's process in the LSP Consoles can be read on the dark tooltip of a light theme
- For plugin developers: `LSPClientFeatures` and `LanguageServerItem` give the opened documents of their language server, and `LanguageServerManager.getStartedLanguageServers(id)` finds a started language server without starting one, and `LanguageServerManager.getLanguageServers(PsiFile, …)` gives the language servers of a file with the file connected (see [LSP support](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPSupport.md#implementation)); `LSPCompletionFeature.isCommitCharacter` and `useFuzzyMatching`, `LSPCodeLensFeature.getAnchor` and `getTooltip`, `LSPInlayHintFeature.getMaximumLength`, and `LSPSemanticTokensFeature.getCustomSemanticTokenTypes` and `getCustomSemanticTokenModifiers`

See the full list of changes in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/34?closed=1).

## 0.30.2

- **Debugging (DAP)**: [Step Back and Reverse Continue](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#step-back-and-reverse-continue); the Threads tab shows which threads are running, stopped or exited, with [Terminate Thread](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#terminate-a-thread); Jump to Source opens a variable's declaration, and Jump to Value Source the source of its value; Set Value on an Evaluate result
- Pause is available in a running debug session, so that a program in an endless loop can be paused, not only stopped
- The [debug console](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#debug-console) shows the ANSI colours of the debug adapter's output, indents the output of a group, links an output to its source location, and shows the debugged process with its PID
- Fixed debug sessions that showed the program running, without frames or variables, after a stop that came during Reset Frame, Reverse Continue, Step Back, a refused Resume or step, or a `continued` event
- A DAP configuration created from a file starts in the file's directory, and the Working directory and File of a DAP run configuration take `~` and relative paths
- **Snippet edits** (`SnippetTextEdit`, LSP 3.18): a workspace edit or code action can insert snippets, and the first one starts as a live template. Snippets link the placeholders that share an index, and no longer insert a stray `}` for a nested placeholder
- **Completion**: the item that the language server preselects is selected, and with the `InsertReplaceEdit` items that servers such as typescript-language-server send, Tab replaces the whole word and Enter inserts at the caret. Completion works after a `:` in a comment, and accepting an item inside a word no longer leaves part of the old word
- A warning in the editor when IntelliJ 2026.3's own LSP client also serves a file that LSP4IJ serves, which shows every diagnostic, completion and hover twice
- Fixed a save right after another, which skipped `textDocument/willSaveWaitUntil`, so the server's edits on save were missing from the saved file: on IntelliJ 2025.3 and later after typing, and on any version for a second save that was queued
- Fixed diagnostics: 32 diagnostics or more whose ranges are nested, equal or separate no longer fail with "Comparison method violates its general contract!", which showed none of them, and a diagnostic without a range is ignored instead of failing its whole list
- Find Usages lists a reference once when both the language plugin and the language server find it, and no longer lists the declaration again as a reference
- Fixed freezes: a diagnostics refresh no longer deadlocks with a write action of the UI thread, the stop of a language server no longer waits for one, and Search Everywhere stops waiting for a language server's `workspace/symbol` answer after 10 seconds
- A language server that fails to start, or a document matcher that fails, no longer takes away the features of the file's other language servers, and a language server added while several projects are open starts only for each project's own files
- Call hierarchy, type hierarchy and file operations work with a language server that registers them dynamically
- A user-defined language server without a working directory starts in the project's directory, with that directory's environment
- **GitHub downloads**: installers send a [GitHub token](https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md#github-token), from `GITHUB_TOKEN` or `GH_TOKEN` or from a new field of the LSP4IJ settings stored in the Password Safe, which raises the GitHub API's rate limit from 60 to 5,000 requests an hour, and a failed installation says why
- Installers count a server as installed only once it answers `initialize`, give the language server the command of the file that they found, and log their commands to idea.log. The installer of a debug adapter runs in the project's directory, as a language server's does, so that it finds the tools that mise or asdf select
- The TypeScript Language Server template installs TypeScript 6, as TypeScript 7 has no tsserver. A server installed from the template before keeps its own installer: run `npm install typescript@6 --force` in its folder, or create it again
- Added the Erlang Language Platform (ELP), edb, C# (OmniSharp), Zig (ZLS) and Lua (LuaLS) templates, and the CodeLLDB template debugs Zig programs
- LSP4IJ uses no internal IntelliJ API, and no API scheduled for removal, on IntelliJ 2024.2 to 2026.3
- For plugin developers: `LSPDocumentSymbolFeature.matchesPsiElement` is deprecated for removal, `LSPCompletionFeature.isPreselect(CompletionItem)` decides whether the lookup selects an item that the language server preselects, and `DAPClient` has public methods for `stepBack`, `reverseContinue`, `locations`, `setExpression` and `terminateThreads` (see the [DAP developer guide](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/DeveloperGuide.md))

See the full list of changes in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/33?closed=1).

## 0.30.1

- The same plugin as 0.30.0, released again under a new version number because the creation of the 0.30.0 GitHub release failed. It has no other change

## 0.30.0

- **Debugging (DAP)**: added pause, function and data breakpoints, hit conditions, logpoints, Reset Frame, Step Only the Current Thread, a Debug console, inline values from the language server, lazy, paged and hexadecimal variables, and Loaded Sources and Modules tabs, and a debug adapter's `capabilities` event applies, as one that enables Set Value after launch (see the [DAP user guide](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md))
- **Debug adapters with child sessions**, as vscode-js-debug starts for iframes and workers: the debug session runs until the last session of the tree ends, a breakpoint stays verified while one session binds it, and a session whose connection closes without `terminated` ends as if it had sent it
- The Variables view shows a string as the debug adapter sends it, with its quotes and escapes, as VS Code does: a string with quotes of its own, such as `"'test'"`, keeps them, and vscode-js-debug's strings keep their single quotes
- **Several instances of one language server per project**, each with its own root and environment, configured with `serverInstances`, and `${instanceRoot}` in the command and the working directory (see the [user guide](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserDefinedLanguageServer.md#several-language-server-instances) and the [developer guide](https://github.com/redhat-developer/lsp4ij/blob/main/docs/DeveloperGuide.md#several-language-server-instances))
- **Language servers over a TCP socket**: attach to a running language server, or let LSP4IJ start it, on `127.0.0.1` or `::1` (see [Transport](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserDefinedLanguageServer.md#transport) and [SocketStreamConnectionProvider](https://github.com/redhat-developer/lsp4ij/blob/main/docs/DeveloperGuide.md#socketstreamconnectionprovider)). A debug adapter that LSP4IJ reaches by its port alone is reached on either address too (see the [DAP developer guide](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/DeveloperGuide.md#transport))
- Changing the transport of a language server created from a template that gives an argument for each transport, as the CSS and ESLint templates do, swaps that argument in the command, such as `--stdio` for `--socket=${port}` (see [Transports](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserDefinedLanguageServerTemplate.md#transports))
- Added support for [workspace diagnostics](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPSupport.md#workspace-diagnostics), [`workspace/textDocumentContent`](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPSupport.md#text-document-content), [`textDocument/willSave` and `willSaveWaitUntil`](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPSupport.md#will-save), and [linked editing ranges](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPSupport.md#linked-editing-range)
- Added support for the [inline value](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPSupport.md#inline-value) and [folding range](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPSupport.md#folding-range) refresh requests, [`workspaceSymbol/resolve`](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPSupport.md#workspace-symbol), and the per-signature `activeParameter` of [signature help](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPSupport.md#signature-help)
- A language server or DAP server gets the environment of its working directory from the IDE's environment customizers, such as mise's (see [Environment variables](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserDefinedLanguageServer.md#environment-variables))
- Fixed document synchronization: `didOpen`, `didChange` and `didClose` are always sent in order, and moved or renamed files are connected again at their new place
- Fixed workspace edits: document versions are checked before an edit applies, and the documents without an editor that an edit changes are saved
- Fixed freezes and deadlocks, orphaned language server processes at startup, and disposed language servers that started again
- A language server that fails to start is started again after a pause that grows to 30 seconds, instead of at once, and is disabled after 20 failed starts within 10 minutes, with a notification to enable and start it again
- Fixed templates that started their language server through `sh -c` without its arguments, as TypeScript's and gopls's did, or through `sh -s`, as Ruby LSP's did, and the jq-lsp, luau-lsp, erlang-ls, jdtls, clangd and Dart templates. A language server created from one of these templates before 0.30.0 keeps its command: create it again from the [template](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserDefinedLanguageServer.md#default-template), or remove `sh -c` or `sh -s` from its command
- The language servers and debug adapters that LSP4IJ installs, and those of the CSS, ESLint, luau-lsp and erlang-ls templates, start when the home or project directory has a space, as `C:\Users\Jane Doe`. A server installed before 0.30.0 keeps its command: put the path in it in double quotes
- LSP inlay hints are listed in `Settings | Editor | Inlay Hints`, and the settings page is named [`Language Servers (LSP4IJ)`](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserGuide.md#language-servers-preferences)
- Replaced 17 of the 18 usages of API that IntelliJ 2026.3 schedules for removal
- For plugin developers: `DebugAdapterDescriptor.createStartServerCommandLine(String, Map, boolean)` is deprecated for the method that also takes the working directory (see the [DAP developer guide](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/DeveloperGuide.md#the-process)), and `DAPDebugProcess.findBreakpointById(Integer)` and `BreakpointHandlerBase.DAP_BREAKPOINT_ID` for `findBreakpointById(IDebugProtocolServer, Integer)`, since each session of a tree gives a breakpoint its own id. `DAPDebuggerEditorsProvider.createExpressionCodeFragment(Project, String, FileType, Language)` is deprecated for the method that also takes `isPhysical`, `LSPFormattingParams.textRange()` and `LSPFormattingSupport.format` with one `TextRange` for those with a list of ranges, and `LSPInlayHintsProvider.PROVIDER_ID` for `getProviderId(String)`. LSP4IJ bundles LSP4J's debug modules at 1.0.0, the version of its other LSP4J modules, instead of 0.21.0: `DataBreakpointInfoArguments`' `frameId` is an `Integer` there. The API of the socket transport, such as `SocketStreamConnectionProvider`, is no longer experimental
- Added the SysML and Cpp language server templates

See the full list of changes in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/31?closed=1).

## 0.21.0

- **Fixed LSP timeout deadlocks** (#1648): replaced all `waitUntilDone` calls with `ProgressIndicatorUtils.awaitWithCheckCanceled` to cooperate with IntelliJ's ReadAction/WriteAction protocol
- Fixed EDT freezes (#1604, #1620, #1629, #1637) and `Too many non-blocking read actions` (#1614)
- Fixed IntelliJ 2026.2 compatibility (#1633): structure view dependency, Alarm Disposable, Disassembly View (#1636)
- Fixed memory leaks (#1644) and NPE while unloading LSP4IJ (#1632)
- Fixed on-type formatting running before `didChange` (#1624)
- Fixed DAP output not displaying empty lines (#1651)
- Fixed `toUri` with directory paths (#1623)
- Fixed security issue: removed historical malware link from README (#1631)
- Removed telemetry (#1640) and improved Disassembly View (#1645)
- Added Candor, Language 1C (BSL), and BBj language server templates

See the full list of changes in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/30?closed=1).

## 0.20.1

- Fix bug with invalid MCP view

See the full list of changes in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/29?closed=1).

## 0.20.0

- **Fixed ReadAction/WriteAction deadlocks** following [JetBrains best practices](https://blog.jetbrains.com/platform/2026/03/ui-freezes-and-the-dangers-of-non-cancellable-read-actions-in-background-threads/) for non-cancellable read actions
- **Adaptive LSP timeouts**: dynamically adjust timeouts based on execution context (ReadAction, WriteAction, EDT.)
- Added support for `textDocument/colorPresentation`
- Added support for `textDocument/inlineCompletion`
- Improved code action handling: show all available actions (not just first), better quickfix integration
- Performance improvements: async loading of explorer/console, reduced unnecessary refreshes for colors/inlay hints
- Fixed memory leak issues and improved cancellation handling
- Enhanced `textDocument/documentLink` navigation for external libraries
- Added Perl LSP &amp; DAP as user-defined language servers
- Fixed Remote Development (Gateway) diagnostics display

See the full list of changes in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/28?closed=1).

## 0.19.4

- Added support for debugger [Smart Step Into](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#smart-step-into) action via DAP `StepInTargets`
- Added [Advanced Workspace folders](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserDefinedLanguageServer.md#workspace-folders-tab) support
- Added [filters](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserGuide.md#filters) for LSP Structure View
- Improved definition navigation: open references if definition result has the same range as clicked offset
- Support for **dynamic plugin unloading** via disposable listeners and cleanup logic
- Fixed text edits ordering to comply with LSP spec (same position edits)
- Fixed various DAP issues including `AbstractMethodError` in Smart Step Into handler
- Fixed `InlayHintsPassFactory` compatibility with IntelliJ 2026.2 EAP
- Fixed definition/declaration request error reporting
- Replaced deprecated internal API for IntelliJ 2026.2+ compatibility

See the full list of changes in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/27?closed=1).

## 0.19.3

- Provide [Custom launch Builder](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPApi.md#custom-launcher-builder) API
- Improve performance
- Fixed several bugs and improved overall **stability** for LSP and DAP

See the full list of changes in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/26?closed=1).

## 0.19.2

- Improve performance
- Fixing bugs

See the full list of changes in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/25?closed=1).

## 0.19.1

- Fix file Uri support for JAR and WSL

See the full list of changes in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/24?closed=1).

## 0.19.0

- Fixed several bugs and improved overall **stability** for LSP and DAP

See the full list of changes in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/23?closed=1).

## 0.18.0

- Added API to customize **tab size** and **insert spaces** behavior in LSP formatting
- Added **syntax highlighting** for DAP disassembly
- Introduced API to customize **DAP expressions**
- Fixed several bugs and improved overall **stability** for LSP and DAP

See the full list of changes in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/22?closed=1).

## 0.17.0

- Improved language server lifecycle management (start/stop/restart) to prevent unexpected errors
- Fixed various bugs and improved stability for LSP and DAP

See the full list of changes in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/21?closed=1).

## 0.16.1

- fix Hit CancellationException when using "Shift+Shift" (Search Everywhere)
- fix DAPDebuggerEvaluator.getExpressionInfoAtOffsetAsync must not return null

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/20?closed=1).

## 0.16.0

- DAP support for [Disassembly](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md#disassemble)
- Various bug fixes and stability improvements for LSP and DAP

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/19?closed=1).

## 0.15.0

- Improved DAP support: added `runInTerminal` and thread panels
- DAP API enhancements: customize breakpoint types and settings editors
- Various bug fixes and stability improvements

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/18?closed=1).

## 0.14.2

- Fix bug to show the “Install Server” notification only for `TextMate` and `PlainText` files.
- Add [jq-lsp](https://github.com/redhat-developer/lsp4ij/blob/main/docs/user-defined-ls/jq-lsp.md) user defined language server.
- Add [terraform-ls](https://github.com/redhat-developer/lsp4ij/blob/main/docs/user-defined-ls/terraform-ls.md) user defined language server.

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/17?closed=1).

## 0.14.1

- Show the “Install Server” notification only for `TextMate` and `PlainText` files.
- Install language servers via `npm` in `node_modules`.

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/16?closed=1).

## 0.14.0

- Support for declarative installers for Language Servers and Debug Adapters — [Learn more](https://github.com/redhat-developer/lsp4ij/blob/main/docs/UserDefinedLanguageServerTemplate.md#installer-descriptor)
- Display installation status and provide install actions directly in the LSP Explorer
- New API: `LanguageServerSettingsContributor` to allow IntelliJ plugins to contribute custom UI settings — [See usage](https://github.com/redhat-developer/lsp4ij/blob/main/docs/DeveloperGuide.md#contribute-to-ui-settings)
- New language server templates: Ada, Astro, Camel, Clangd, Dart, Luau, Ruby, SDL, and Svelte
- New debug adapter template: CodeLLDB
- Performance improvements for workspace symbol resolution
- Various bug fixes and stability enhancements

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/15?closed=1).

## 0.13.0

- Report problem in the project view
- Improved IntelliJ startup performance by launching the language server only for visible editors
- Performance improvements for diagnostics
- Hide Semantic Tokens Inspector from toolbar
- Support for conditional / exception DAP breakpoints
- Fixing bugs

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/14?closed=1).

## 0.12.0

- Support for textDocument/diagnostic (Pull diagnostic)
- Support for 'Inspect Code...' to show diagnostics from opened/closed files
- Support for breadcrumbs/sticky lines based on LSP DocumentSymbol
- Resolve CodeLens only for visible view port
- Performance improvements for LSP inlay hints, code lenses and semantic tokens
- Fixing bugs

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/13?closed=1).

## 0.11.0

- Performance improvements for LSP inlay hints
- Performance improvements for LSP semantic tokens
- Enhanced TextMate editing experience
- [Language Server Installer API](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPApi.md#language-server-installer) introduced
- Improved Debug DAP support, now with "attach" functionality for supporting [Python - Debugpy](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/user-defined-dap/python-debugpy.md)
- New (experimental) [extension point to register a DAP server](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/DeveloperGuide.md) introduced
- Fixing bugs

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/12?closed=1).

## 0.10.0

- [Debug Adapter Protocol](https://github.com/redhat-developer/lsp4ij/blob/main/docs/dap/UserGuide.md) support
- LSP textDocument/onTypeFormatting support
- On type formating client side, based on LSP selectionRanges / foldingRange
- LSP Inlay Hints improvement by adopting no deprecated codeInsight.declarativeInlayProviderFactory extension point.
- LSP API to customize file URI
- LSP API to customize LSP progress
- Fixing bugs

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/11?closed=1).

## 0.9.0

- Support for [Selection Range](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPSupport.md#selection-range)
- Use standard menu Implementation(s) (Ctrl+Alt+B) to execute [Implementation](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPSupport.md#implementation)
- Use standard menu Type Declaration (Ctrl+Shift+B) to execute [Type definition](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPSupport.md#type-definition)
- LSP code folding improvements for braced blocks and code block provider implementation based on that same information
- Show workspace symbols with Class, Struct, Type kind in the standard Class tab (Ctrl+N)
- Provide completion, validation, etc for configuring user-defined language servers based on JSON Schema
- Fixing bugs

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/10?closed=1).

## 0.8.1

- Remove using internal API ProjectIndexingActivityHistoryListener
- JSON support for configuring user-defined language servers
- Fixing bugs

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/9?closed=1).

## 0.8.0

- Support for [Call Hierarchy](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPSupport.md#call-hierarchy)
- Support for [Type Hierarchy](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPSupport.md#type-hierarchy)
- Starting the language servers after all projects are indexed to ensure very good performance of the IntelliJ startup
- Fixing bugs

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/8?closed=1).

## 0.7.0

- Support for documentSelector in [registerCapability](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#client_registerCapability)
- Provide the [LSP client features API](https://github.com/redhat-developer/lsp4ij/blob/main/docs/LSPApi.md)

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/7?closed=1).

## 0.6.0

- Support for textDocument/documentSymbol
- Provide a new way to connect to a language server with [OSProcessStreamConnectionProvider](https://github.com/redhat-developer/lsp4ij/blob/main/docs/DeveloperGuide.md#osprocessstreamconnectionprovider)
- Fixing bugs

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/6?closed=1).

## 0.5.0

- Fixing bugs

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/5?closed=1).

## 0.4.0

- Support for workspace/symbol
- Fixing bugs

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/4?closed=1).

## 0.3.0

- Support for textDocument/semanticTokens
- Support file link in hover
- Improve performance
- Fixing bugs

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/3?closed=1).

## 0.0.2

- Provide an API to enable/disable &amp; start/stop language server
- Support for syntax coloration for Markdown code block and indented blockquote on hover, completion documentation.
- Support 'deprecated'/'unnecessary' diagnostic tags
- Support for LSP 'workspace/configuration'
- Support for triggered chars in LSP completion support
- Support for labelDetails in completion
- Display platform file icons on completion
- Provides menu for LSP implementation/references/declaration/type definition
- Export user defined language server
- Support Macros in the start LS command
- Improve performance
- Fixing bugs

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/2?closed=1).

## 0.0.1

- Initial release

Learn more in the [changelog](https://github.com/redhat-developer/lsp4ij/milestone/1?closed=1).
