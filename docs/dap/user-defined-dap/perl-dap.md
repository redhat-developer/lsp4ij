# Perl DAP server

To debug [Perl](https://www.perl.org/) files, you can use the `perl-dap` DAP server of
[perl-lsp](https://github.com/EffortlessMetrics/perl-lsp). See the
[DAP user guide of perl-lsp](https://github.com/EffortlessMetrics/perl-lsp/blob/master/docs/tutorials/DAP_USER_GUIDE.md)
for its features and its launch and attach parameters.

## Configure DAP server

1. [Install Perl](https://www.perl.org/get.html), which runs the scripts that you debug.

2. Create a DAP Run/Debug configuration, and in the `Server` tab, click on `create a new server`.

3. Select the `Perl Debugging` template, and click on `OK`. This fills:

   * the command, `"$USER_HOME$/.lsp4ij/dap/perl-dap/perl-dap"` (`perl-dap.exe` on Windows), where the installer of
     the template puts the DAP server;
   * the file mappings, for `*.pl`, `*.pm`, `*.t` and the other Perl files;
   * the launch configurations (`Debug Script`, `Debug with Custom Libs`, `Debug with Environment`, `Debug in WSL`) and
     the attach configurations (`Attach by PID`, `Attach by TCP`).

The first time the DAP server starts, the installer downloads the `perllsp-*-<target>` archive of the latest
[perl-lsp release](https://github.com/EffortlessMetrics/perl-lsp/releases) for your OS and architecture, which has
`perl-dap`, and extracts its content into `$USER_HOME$/.lsp4ij/dap/perl-dap`, where the command starts it.

To install `perl-dap` yourself, extract that archive into a folder of your choice, replace
`$USER_HOME$/.lsp4ij/dap/perl-dap` with that folder in the command, and empty the `Installer` tab, so that LSP4IJ
doesn't install the DAP server.

## Attach to a Perl process

Both attach configurations start perl-dap, as a launch does, and send it the attach request: the template checks
`Start the debug adapter, and send it the attach request` in the `Attach` debug mode (see [Attach](../UserGuide.md#attach)).
You don't start `perl-dap --socket` yourself.

- `Attach by PID`: set `processId` to the id of the running Perl process. perl-dap controls it with signals.
- `Attach by TCP`: perl-dap connects to a Perl debugger which listens at `host` and `port`, an IP address such as
  `127.0.0.1`, which perl-dap 0.17.0 requires instead of a host name.

To connect to a `perl-dap --socket --port 13603` that you started yourself instead, uncheck
`Start the debug adapter, and send it the attach request`, and set the `Port` of the `Attach` debug mode to `13603`.

## Language Support

If you need language support for Perl (completion, validation, etc.), you can
[configure the Perl Language Server](../../user-defined-ls/perl-lsp.md).
