# DAP support

The current implementation of `LSP4IJ` does not yet fully adhere to the [DAP (Debug Adapter Protocol) specification](https://microsoft.github.io/debug-adapter-protocol//specification.html).
This section provides an overview of the supported DAP features for IntelliJ:

## Events

Current state of [Events](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events) support:

* ✅ [Breakpoint](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Breakpoint).
* ✅ [Capabilities](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Capabilities): the capabilities that the debug adapter announces after `initialize` update those of its session. The function and data breakpoints are sent again when their support is turned on or off, the exception breakpoint filters when they change, and the instruction breakpoints once the debug adapter supports disassembling.
* ✅ [Continued](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Continued): when the debug adapter says that the program continued, as after a step typed in the Debug console, the session shows it running: the frames and variables of the stop are cleared, Resume and the steps are disabled, and Pause is enabled. A thread which continues alone (`allThreadsContinued: false`) resumes the session only when the session is suspended at that thread; for another thread, the session stays suspended, the `Threads` tab shows that thread running, and the `Frames` view shows `Frames not available: the thread is running` instead of its frames. In a tree of sessions started with `startDebugging`, the event of one session doesn't resume a stop of another.
* ✅ [Exited](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Exited): the console shows the exit code of the debugged program when the debug adapter's process ends.
* ✅ [Initialized](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Initialized).
* ✅ [Invalidated](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Invalidated).
* ✅ [LoadedSource](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_LoadedSource).
* ✅ [Memory](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Memory): the Memory view reads again the bytes that the event names (see [user guide](./UserGuide.md#memory)).
* ✅ [Module](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Module).
* ✅ [Output](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Output) (see [user guide](./UserGuide.md#console-output)): the console indents the lines of a `group` by its nesting level, as VS Code shows the output of `console.group()`. The output of `start` and `startCollapsed` is the header of the group, at the level where the group starts, and the output of `end` is at the outer level. In a tree of sessions started with `startDebugging`, each session has its own groups. The lines of a group fold under its header, from the end of the header line to the end of the last line of the group: a `startCollapsed` group is folded, and stays folded while its output comes, and the others are expanded. A fold that the user expands or collapses keeps that state while the group goes on. The output of the category `telemetry`, which DAP sends to telemetry instead of the client, isn't shown: LSP4IJ logs it at DEBUG. With the `supportsANSIStyling` client capability, it shows the ANSI styles of the output, such as colours and bold, instead of their escape sequences, as a run console does. Text without an ANSI style keeps the colour of its category, such as red for `stderr`, and a style continues in the next event of the same category. When the event gives a `source` and a `line`, a link after the output, such as `app.js:12`, opens that line and `column` in the local file of the source's `path` or in the text of its `sourceReference`; else a `locationReference` gives a link, "Jump to Value Source", which asks for its location with the `locations` request when it is clicked, until the program stops or resumes. Structured output, whose `variablesReference` is greater than 0, as an object that the program logs, gets a link `Show Value` after it, even without text, which shows the tree of its value in a popup, whose children are asked for with the `variables` request, until the program stops or resumes.
* ✅ [Process](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Process): the console shows which process the debug adapter debugs, with its PID and how it was started when the event gives them, such as `Debugging process '/path/app' (PID 1234, launched)`; the line of a child session started with `startDebugging` names that session (see [user guide](./UserGuide.md#debugged-process)).
* ✅ [ProgressEnd](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_ProgressEnd): ends the background task of the progress.
* ✅ [ProgressStart](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_ProgressStart): with the `supportsProgressReporting` client capability, a progress of the debug adapter, such as lldb-dap's, shows as a background task, titled with the name of the debug session and the title of the progress, as `app: Loading symbols`, once it has gone on for 500 ms, as in VS Code. A task shows the message of the progress and its percentage, or an indeterminate bar without one. The task of a `cancellable` progress has a cancel button, which sends the `cancel` request with its `progressId`, as VS Code does, whether the debug adapter declares `supportsCancelRequest` or not: vscode-js-debug accepts it for its wait for the browser's approval without declaring it. The progress then goes on until its `progressEnd`, and its updates are ignored. Each session started with `startDebugging` has its own progresses, and the end of a session ends them.
* ✅ [ProgressUpdate](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_ProgressUpdate): an update without a `message` keeps the message, and one without a `percentage` shows none.
* ✅ [Stopped](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Stopped): the `Threads` tab shows the thread which stopped as stopped, or all threads with `allThreadsStopped`.
* ✅ [Terminated](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Terminated). With `restart`, the configuration runs again, in the same tab, and its `launch` or `attach` request sends the value of `restart` as `__restart`.
* ✅ [Thread](https://microsoft.github.io/debug-adapter-protocol//specification.html#Events_Thread): the `Threads` tab shows a thread which exited as `exited`, and a thread which started as running.
 
## Requests

Current state of [Requests](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests) support:

* ✅ [Attach](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Attach).
* ✅ [BreakpointLocations](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_BreakpointLocations), with the `supportsBreakpointLocationsRequest` capability: while a DAP session runs, a line with two or more locations offers a breakpoint on the whole line or on one of them, whose `column` `setBreakpoints` sends (see [user guide](./UserGuide.md#breakpoints-on-one-location-of-a-line)).
* ✅ [Cancel](https://microsoft.github.io/debug-adapter-protocol//specification.html#Base_Protocol_Cancel): a request which LSP4IJ cancels is cancelled with the `cancel` request when the debug adapter supports it (`supportsCancelRequest`), and is otherwise only dropped on the client. The Debug console cancels its `completions` request when the completion is cancelled, as when the user types on. The cancel of a progress is sent with its `progressId` (see `ProgressStart`).
* ✅ [Completions](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Completions) (see [user guide](./UserGuide.md#completion)).
* ✅ [ConfigurationDone](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_ConfigurationDone).
* ✅ [Continue](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Continue).
* ✅ [DataBreakpointInfo](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_DataBreakpointInfo) (see [user guide](./UserGuide.md#data-breakpoints)).
* ✅ [Disassemble](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Disassemble) (see [user guide](./UserGuide.md#disassemble)).
* ✅ [Disconnect](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Disconnect).
* ✅ [Evaluate](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Evaluate) (see [user guide](./UserGuide.md#evaluate-expression)).
* ✅ [ExceptionInfo](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_ExceptionInfo).
* ✅ [Goto](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Goto), with the `supportsGotoTargetsRequest` capability (see [user guide](./UserGuide.md#jump-to-cursor)).
* ✅ [GotoTargets](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_GotoTargets), with the `supportsGotoTargetsRequest` capability (see [user guide](./UserGuide.md#jump-to-cursor)).
* ✅ [Initialize](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Initialize).
* ✅ [Launch](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Launch). 
* ✅ [LoadedSources](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_LoadedSources).
* ✅ [Locations](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Locations), for the `valueLocationReference` of a variable or an evaluated expression, which `Jump to Value Source` opens, and for the `declarationLocationReference` of a variable, which `Jump to Source` opens (see [user guide](./UserGuide.md#jump-to-value-source)).
* ✅ [Modules](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Modules).
* ✅ [Next](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Next).
* ✅ [Pause](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Pause).
* ✅ [ReadMemory](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_ReadMemory), with the `supportsReadMemoryRequest` capability: `View Memory` (see [user guide](./UserGuide.md#memory)).
* ✅ [Restart](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Restart), with the `supportsRestartRequest` capability, also when a `capabilities` event announces it: **Restart Debug Session** restarts the program in the same session, with the configuration resolved again (see [user guide](./UserGuide.md#restart-debug-session)).
* ✅ [RestartFrame](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_RestartFrame), with the `supportsRestartFrame` capability and the `canRestart` property of a stack frame (see [user guide](./UserGuide.md#reset-frame)).
* ✅ [ReverseContinue](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_ReverseContinue), with the `supportsStepBack` capability (see [user guide](./UserGuide.md#step-back-and-reverse-continue)).
* ✅ [Scopes](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Scopes).
* ✅ [SetBreakpoints](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_SetBreakpoints) (see [user guide](./UserGuide.md#adding-breakpoint)).
* ✅ [SetDataBreakpoints](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_SetDataBreakpoints), with the `supportsDataBreakpoints` capability and the [DataBreakpoint](https://microsoft.github.io/debug-adapter-protocol//specification.html#Types_DataBreakpoint) type (see [user guide](./UserGuide.md#data-breakpoints)).
* ✅ [SetExceptionBreakpoints](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_SetExceptionBreakpoints) (see [user guide](./UserGuide.md#exception-breakpoint))
* ✅ [SetExpression](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_SetExpression), with the `supportsSetExpression` capability (see [user guide](./UserGuide.md#set-value)).
* ✅ [SetFunctionBreakpoints](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_SetFunctionBreakpoints), with the `supportsFunctionBreakpoints` capability and the [FunctionBreakpoint](https://microsoft.github.io/debug-adapter-protocol//specification.html#Types_FunctionBreakpoint) type (see [user guide](./UserGuide.md#function-breakpoints)).
* ✅ [SetInstructionBreakpoints](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_SetInstructionBreakpoints) (see [user guide](./UserGuide.md#disassemble)).
* ✅ [SetVariable](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_SetVariable).
* ✅ [Source](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Source).
* ✅ [StackTrace](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_StackTrace).
* ✅ [StepBack](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_StepBack), with the `supportsStepBack` capability (see [user guide](./UserGuide.md#step-back-and-reverse-continue)).
* ✅ [StepIn](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_StepIn).
* ✅ [StepInTargets](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_StepInTargets).
* ✅ [StepOut](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_StepOut).
* ✅ [Terminate](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Terminate).
* ✅ [TerminateThreads](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_TerminateThreads), with the `supportsTerminateThreadsRequest` capability: `Terminate Thread` in the context menu of the `Threads` tab terminates the selected threads, or the thread of the selected frame in the `Frames` view, in the DAP session they belong to (see [user guide](./UserGuide.md#terminate-a-thread)).
* ✅ [Threads](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Threads).
* ✅ [Variables](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_Variables).
* ✅ [WriteMemory](https://microsoft.github.io/debug-adapter-protocol//specification.html#Requests_WriteMemory), with the `supportsWriteMemoryRequest` capability: a byte typed in the Memory view (see [user guide](./UserGuide.md#memory)).

## Reverse Requests

Current state of [Reverse Requests](https://microsoft.github.io/debug-adapter-protocol//specification.html#Reverse_Requests) support:

* ✅ [RunInTerminal](https://microsoft.github.io/debug-adapter-protocol//specification.html#Reverse_Requests_RunInTerminal) (see [user guide](./UserGuide.md#run-in-terminal)), with `argsCanBeInterpretedByShell`: the shell of the terminal gets the arguments as they are (see [user guide](./UserGuide.md#arguments-interpreted-by-the-shell)).
* ✅ [StartDebugging](https://microsoft.github.io/debug-adapter-protocol//specification.html#Reverse_Requests_StartDebugging).