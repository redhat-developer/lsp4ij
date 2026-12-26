# basedpyright

[basedpyright](https://docs.basedpyright.com/) is a language server for Python, built on
[Pyright](https://github.com/microsoft/pyright). The `basedpyright` template gives Python files and the Python cells of
Jupyter notebooks its diagnostics: see [Notebooks](../UserGuide.md#notebooks) for the IDE plugins that notebooks need,
and an example.

## Install the language server

1. **Open the New Language Server Dialog**. This can usually be found under the IDE settings related to Language Server
   Protocol (LSP). For more information, refer to the
   [New Language Server Dialog documentation](../UserDefinedLanguageServer.md#new-language-server-dialog).

2. **Select `basedpyright` as the template** from the available options.
   This will populate:

   * the command with `basedpyright-langserver --stdio`, the basedpyright on the PATH;
   * the mappings with Python files, with the file name patterns `*.py` and `*.pyi`, and with Jupyter notebooks, with
     `*.ipynb`: a mapping of `*.py` files or of the Python language doesn't match notebooks;
   * the `Initialization Options` of the `Configuration` tab with `{"disablePullDiagnostics": true}`, so that
     basedpyright sends its diagnostics itself: LSP4IJ doesn't pull the diagnostics of the cells of a notebook.

3. **Click OK**.

When a Python file or a notebook is opened the first time, the installer checks that the command starts basedpyright. If it doesn't,
the installer installs the `basedpyright` npm package into `$USER_HOME$/.lsp4ij/lsp/basedpyright` with
`npm init -y` and `npm install`, and sets the command to
`"$USER_HOME$/.lsp4ij/lsp/basedpyright/node_modules/.bin/basedpyright-langserver" --stdio`
(`basedpyright-langserver.cmd` on Windows). You need [Node.js](https://nodejs.org/en/download), with `npm`, on your
PATH for that; without Node.js, the installation says so.

To install basedpyright yourself, without Node.js, run `pip install basedpyright` in a terminal, or
`pipx install basedpyright` or `uv tool install basedpyright` if `pip` fails with `externally-managed-environment`, as
with the Python of Homebrew or Debian. Keep the command of the template: the installer then finds
`basedpyright-langserver` on the PATH and installs nothing. If the IDE doesn't find it on its PATH, set the command in
the `Server` tab to its full path.

## Python files

The template maps Python files, `*.py` and `*.pyi`, with the language id `python`. In an IDE without Python support,
as PhpStorm or RubyMine, the banner above a Python file suggests the template, and basedpyright then checks Python files
out of the box.

In PyCharm, and in an IDE with the Python plugin, which notebooks need, the IDE supports Python files itself, and
basedpyright would check them a second time, with duplicate diagnostics, completion and hover. There, the banner above
a Jupyter notebook suggests the template, and the language server created from it maps only the notebooks, `*.ipynb`
(since LSP4IJ 0.31.1). PyCharm also checks the Python of notebook cells itself, so the cells get basedpyright's
diagnostics next to PyCharm's, as the banner says: `Dismiss` hides the suggestion if you don't want them. A language server created with
`New Language Server` gets all the mappings of the template: remove the `*.py` and `*.pyi` patterns in the `Mappings`
tab to keep basedpyright to notebooks. PyCharm can also run basedpyright for Python files itself, as an
[LSP tool](https://www.jetbrains.com/help/pycharm/lsp-tools.html).

## Python environment

basedpyright resolves the imports of your code with a Python environment, which it reads from the `pyproject.toml`
(`[tool.basedpyright]`) or the `pyrightconfig.json` of the project, as `venvPath` and `venv` for a virtual
environment. Without one, it uses the `python` on the PATH. See the
[basedpyright documentation](https://docs.basedpyright.com/).
