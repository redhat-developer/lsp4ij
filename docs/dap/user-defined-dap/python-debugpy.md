# Python (debugpy) DAP server

To debug [Python](https://www.python.org/) files, you can use the [Debugpy](https://github.com/microsoft/debugpy) DAP server.

Let’s debug the following `test.py` file:

```python
def main():
    user = "hello world"
    print(user)

if __name__ == "__main__":
    main()
```

![Set Breakpoint](../images/python-debugpy/set_breakpoint.png)

## Configure DAP server

1. [install Python](https://www.python.org/downloads/). After that open a terminal and type `python`:
   ![Python command](../images/python-debugpy/python_command.png)

2. Use `python3 -m pip install debugpy` (`python -m pip install debugpy` on Windows) to install the required
   `debugpy package` for the Python that the template's check and launch command use, before you start your program
   with debugpy as [below](#configure-the-python-file-to-rundebug-with-attach). The installer of the template runs this
   command too when debugpy is missing, but only when a debug session starts, which is after you started your program
   with debugpy, and once you choose **Install** when LSP4IJ asks, as it installs debugpy into your Python (see
   [Installers which install outside LSP4IJ](../../Installer.md#installers-which-install-outside-lsp4ij)). It needs
   `python3` (`python` on Windows) on the PATH of your IDE.

3. Create a test file named `test.py` with a simple Python script that includes a `main()` function printing `"hello world"`

```python
def main():
    user = "hello world"
    print(user)

if __name__ == "__main__":
    main()
```

4. Create a DAP Run/Debug configuration:

   ![DAP Configuration Type](../images/DAP_config_type.png)

5. Next to `Debug adapter`, click on `New…`, which creates a debug adapter in
   `Settings | Build, Execution, Deployment | Debugger | Debug Adapter Protocol`. You can also create it there, with
   `+`, and then choose it in `Debug adapter`.

   ![Create a new debug adapter](../images/DAP_run_configuration_new.png)

6. It opens a new dialog to create DAP server: click `Choose template...` and select the `Python - Debugpy` template:

   ![Select Template](../images/python-debugpy/select_template.png)

7. After clicking on `OK` button, the run configuration uses the new debug adapter:

   ![Select New server](../images/python-debugpy/select_new_server.png)

The template fills the settings of the debug adapter, which `Edit…` opens. The command, in its `Server` tab,
`python3 -m debugpy.adapter` (`python -m debugpy.adapter` on Windows), starts the DAP server of Debugpy for
the [launch configuration](#launch-the-python-file). The [attach configuration](#configure-the-python-file-to-rundebug-with-attach)
doesn't use it: it connects to a program which Debugpy already runs.

![Server tab](../images/python-debugpy/server_tab.png)

8. Enable DAP server traces

If you wish to show DAP request/response traces when you will debug, in the
[`DAP Trace` tab](../UserGuide.md#dap-server-traces):

![Show DAP traces](../images/DAP_trace_tab.png)

you need to add `Trace` with `Modify options` in the run configuration, and select `verbose`.

![Set verbose traces](../images/python-debugpy/set_traces.png)

## Configure file mappings

To set breakpoints in Python files and debug them from the editor, the debug adapter needs mappings, in its `Mappings`
tab in the settings. As you have created it from the `Python - Debugpy` template, the template has filled the file
mappings like this:

![File mappings](../images/python-debugpy/file_mappings.png)

## Launch the Python file

To start the Python file from the debug session, select `Launch` in the run configuration, and the `Launch Python file`
configuration:

```json
{
  "name": "Launch Python file",
  "type": "python",
  "request": "launch",
  "program": "${file}",
  "cwd": "${workspaceFolder}",
  "console": "internalConsole",
  "justMyCode": true
}
```

The DAP server, started with the command, runs the `File` of the run configuration with the Python that runs Debugpy,
and its output goes to the console of the debug session. To run it with another Python, as the one of a virtual
environment, click `Edit DAP parameters` and set its path as the `python` of the DAP parameters, or start the command
of the debug adapter with it.

The Python processes which the program starts, as with `subprocess` or `multiprocessing`, are debugged in the same debug
session (since LSP4IJ 0.31.3): a breakpoint in one of them stops it. To let them run without the debugger, set
`"subProcess": false` in the DAP parameters. LSP4IJ connects to these processes with the `Address` and the `Port` of the
attach of the debug adapter, `$connect.host` and `$connect.port`, which the template sets, also when the run
configuration launches the program.

## Configure the Python file to run/debug with attach

The `Python - Debugpy` debug adapter has an `Attach` configuration, which the run configuration uses in the `Attach`
debug mode:

![DAP run configuration](../images/python-debugpy/run_configuration.png)

1. Select `Attach` as `Debug Mode`.
2. The DAP parameters of the attach, which the run configuration shows read only, are:

```json
{
   "name": "Attach",
   "type": "python",
   "request": "attach",
   "redirectOutput": true,
   "connect": {
      "host": "127.0.0.1",
      "port": 5678
   }
}
```

The `Address` and the `Port`, on the line under `Attach`, are empty: the run configuration uses those of the debug
adapter, `$connect.host` and `$connect.port`, which the empty fields show in grey, and which mean that the
`connect.host` and the `connect.port` of the DAP parameters are the address and the port. You can see on the right of
the fields their values:

![Attach fields preview](../images/python-debugpy/attach_fields_preview.png)

If you don't want to use the DAP parameters, type the address and the port in the fields: the run configuration then has
its own ones:

![Attach fields forced](../images/python-debugpy/attach_fields_forced.png)

The pre-filled configuration uses `"redirectOutput": true` to show output (like print(....))
in the IntelliJ console. Read [Python debugging in VS Code](https://code.visualstudio.com/docs/python/debugging) for more information.

## Set Breakpoint

After applying the run configuration, you should set a breakpoint to files which matches file mappings.
Set a breakpoint in the `test.py` file:

![Set Breakpoint](../images/python-debugpy/set_breakpoint.png)

If your IDE has its own Python debugger (for example PyCharm), clicking the gutter creates a
`Python Line Breakpoint` instead of a `DAP Breakpoint`. This breakpoint is hit as it is, you don't need a
second `DAP Breakpoint` on the same line.
See [Forwarding native line breakpoints](../UserGuide.md#forwarding-native-line-breakpoints).

## Start Python program in a Terminal

Open an `IntelliJ Terminal` (or other terminal), navigate to the directory containing your test file 
and execute the following command to start the debug server:

```
python -m debugpy --wait-for-client --listen 0.0.0.0:5678 test.py
```

This will make the script wait for a debugger to attach. 

![Start program](../images/python-debugpy/start_program.png)

## Debugging

Before starting the configuration, check that the address and the port which the run configuration shows next to
`Address` and `Port`, `127.0.0.1` and `5678`, are those where the command above listens.

You can start the run configuration in either Run or Debug mode. Once started, with `Trace` on, you should see the DAP
messages in the `DAP Trace` tab:

![Debugging / DAP Trace](../images/DAP_trace_tab.png)

You will also see `Threads` and `Variables`:

![Debugging / Threads](../images/python-debugpy/debug_threads_tab.png)

As [Debugpy](https://github.com/microsoft/debugpy) can support completion, you should benefit it:

![Completion](../images/python-debugpy/completion.png)

