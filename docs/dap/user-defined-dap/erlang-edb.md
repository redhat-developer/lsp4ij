# Erlang - edb

To debug [Erlang](https://www.erlang.org/) code, you can use [edb](https://github.com/WhatsApp/edb), the debugger of
WhatsApp, which speaks DAP: `edb dap` talks DAP over its standard input and output. When the debugged node hits a
breakpoint, edb pauses the whole node. See the [DAP guide of edb](https://github.com/WhatsApp/edb/blob/main/docs/DAP.md)
for its launch and attach parameters.

## Configure DAP server

1. [Install Erlang/OTP](https://www.erlang.org/downloads) 28 or later, and make sure that `erl` and `escript` are on
   your PATH: the `edb` launcher runs `erl` to find the version of Erlang/OTP, and then the escript of edb for it.
   edb runs on Linux and macOS; it doesn't support Windows yet.

2. Compile the code to debug with the options `debug_info`, `beam_debug_info` and `beam_debug_stack`, as in the `test`
   profile of your `rebar.config`:

   ```erlang
   {profiles, [
       {test, [
           {erl_opts, [debug_info, beam_debug_info, beam_debug_stack]}
       ]}
   ]}.
   ```

3. Create a DAP Run/Debug configuration, and next to `Debug adapter`, click on `New…`, which creates a debug adapter
   in `Settings | Build, Execution, Deployment | Debugger | Debug Adapter Protocol` (or create it there, with `+`, and
   choose it in `Debug adapter`).

4. Select the `Erlang - edb` template, and click on `OK`: the run configuration uses the new debug adapter. The template
   fills its settings:

   * the command, `edb dap`;
   * the file mappings, for `*.erl` and `*.hrl`;
   * the launch configuration `Launch rebar3 shell`, which edb's README gives: edb asks LSP4IJ to start
     `rebar3 as test shell` in a terminal of the IDE, with the
     [Run In Terminal](../UserGuide.md#run-in-terminal) request, and the shell node then connects to edb.

The first time the DAP server starts, the installer downloads the `edb-<version>.tar.gz` archive of the latest
[edb release](https://github.com/WhatsApp/edb/releases), extracts its content into `$USER_HOME$/.lsp4ij/dap/erlang-edb`,
and sets the command to `"$USER_HOME$/.lsp4ij/dap/erlang-edb/edb" dap`. The archive has the `edb` launcher and an
escript of edb for Erlang/OTP 28 and one for 29 and later, in `otp-28` and `otp-29`, which the launcher finds next to
itself: keep them together. If GitHub can't be reached, the installer downloads edb 1.0.0 instead.

To install edb yourself, extract that archive into a folder of your choice, set the command of the debug adapter to the
`edb` launcher in it followed by `dap`, or keep `edb dap` if the launcher is on your PATH, and empty its `Installer`
tab, so that LSP4IJ doesn't install the DAP server.

## Attach to a running node

edb attaches to a running node with an `attach` request. The template's `Attach to node mynode@localhost` configuration
starts edb, as a launch does, and sends it that request: the template checks `Start the debug adapter, and send it the
attach request` in the `Attach` debug mode, which a run configuration takes when you choose the debug adapter (see
[Attach](../UserGuide.md#attach)).

1. Start the node with debugging support, the `+D` flag, a name and a cookie, for instance:

   ```bash
   erl -sname mynode@localhost -setcookie mycookie +D
   ```

   or `rebar3 shell --sname mynode@localhost --setcookie mycookie` with `+D` in `ERL_FLAGS`.

2. In the run configuration, with the `Attach` debug mode, click `Edit DAP parameters`, and set the `node` and the
   `cookie` in `Use the attach DAP parameters (JSON)` to those of the node. `cwd`, `${workspaceFolder}`, is the folder
   from which edb resolves the node's relative source files.

3. Debug the configuration: edb attaches to the node and pauses it. Stopping the session detaches edb, and the node keeps
   running.

See the [DAP guide of edb](https://github.com/WhatsApp/edb/blob/main/docs/DAP.md#attaching-to-a-node) for the other
attach parameters.

## Language Support

If you need language support for Erlang (completion, validation, etc.), you can
[configure the Erlang Language Platform (ELP)](../../user-defined-ls/erlang-elp.md).
