# GDB

To debug programs compiled from [Ada](https://ada-lang.io/), [C, C++](https://isocpp.org/) or
[Fortran](https://fortran-lang.org/), you can use the
[debug adapter of GDB](https://sourceware.org/gdb/current/onlinedocs/gdb.html/Debug-Adapter-Protocol.html):
`gdb -i dap` talks DAP over its standard input and output. It needs GDB 16 or later, built with Python, as the GDB of
Linux distributions, of [MSYS2](https://www.msys2.org/) on Windows, and of GNAT for Ada are. GDB 14 and 15 have the
debug adapter too, but start the program as soon as they get the `launch` request, before LSP4IJ sets the breakpoints,
and then answer its `configurationDone` request with an error, which ends the debug session: Ubuntu 24.04's GDB is
GDB 15.

## Configure DAP server

1. Install GDB 16 or later, and make sure that `gdb` is on your PATH. On macOS, GDB must be code signed before it can
   debug a program; [CodeLLDB](./codelldb.md) debugs C and C++ there without that.

2. Compile the program with debug information and without optimizations, as `gcc -g -O0`, `gfortran -g -O0` or
   `gprbuild -g` (`-cargs -O0`).

3. Create a DAP Run/Debug configuration, and next to `Debug adapter`, click on `New…`, which creates a debug adapter
   in `Settings | Build, Execution, Deployment | Debugger | Debug Adapter Protocol` (or create it there, with `+`, and
   choose it in `Debug adapter`).

4. Select the `GDB` template, and click on `OK`: the run configuration uses the new debug adapter. The template fills
   its settings:

   * the command, `gdb -i dap`;
   * the file mappings, for the Ada (`*.adb`, `*.ads`, `*.ada`), Fortran (`*.f`, `*.for`, `*.f90`, `*.f95`, `*.f03`,
     `*.f08`), C and C++ files (`*.c`, `*.h`, `*.cpp`, `*.cc`, `*.cxx`, `*.hpp`, `*.hh`, `*.hxx`);
   * the launch configuration `Launch program`, which runs the `File` of the run configuration: set it to the
     program, not to a source file. See the
     [launch parameters of GDB](https://sourceware.org/gdb/current/onlinedocs/gdb.html/Debug-Adapter-Protocol.html)
     for the others, as `stopAtBeginningOfMainSubprogram`, which stops at the start of `main` or of the main subprogram
     of an Ada program.

The installer doesn't install GDB: it checks that `gdb -i dap` starts, and otherwise says how to install GDB.

## Attach to a running process

The template's two attach configurations start GDB's debug adapter, as a launch does, and send it the `attach` request:
the template checks `Start the debug adapter, and send it the attach request` in the `Attach` debug mode, which a run
configuration takes when you choose the debug adapter (see [Attach](../UserGuide.md#attach)). Unlike `launch`, `attach`
works with GDB 15 too. In the run configuration, select `Attach` as `Debug Mode`, choose the attach configuration in
`Use the attach configuration:`, and then click `Edit DAP parameters`, which copies the chosen one, to set the value
which it needs:

- `Attach to a process`: set `pid` to the id of the process, which `ps` gives. On Linux, attaching to a process which
  GDB didn't start needs the right to trace it: most distributions allow it only to root, unless
  `kernel.yama.ptrace_scope` is 0.
- `Attach to a gdbserver`: set `target` to the address of a `gdbserver`, as `localhost:1234` for
  `gdbserver :1234 ./program`, and the `File` of the run configuration to the program, whose symbols GDB reads.

Stopping the session detaches GDB, and the program keeps running.

## Language Support

If you need language support (completion, validation, etc.), you can configure
[clangd](../../user-defined-ls/clangd.md) for C and C++, and the
[Ada Language Server](../../user-defined-ls/ada-language-server.md) for Ada.
