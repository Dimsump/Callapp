from __future__ import annotations

"""Launcher main: start the PySide6 admin UI by default.

If PySide6 or the PySide UI can't start, fall back to the original
tkinter-based `main_tk` application.
"""

import sys
import runpy
from pathlib import Path
import traceback
import ctypes

def _run_pyside_main() -> None:
    # Ensure the repository root is on sys.path so package imports like
    # `desktop_py.*` resolve when this script is executed directly from
    # the `desktop_py` directory (python main.py).
    repo_root = Path(__file__).resolve().parent.parent
    repo_root_str = str(repo_root)
    if repo_root_str not in sys.path:
        sys.path.insert(0, repo_root_str)

    # Try several ways to execute the PySide entry so this launcher
    # behaves correctly when run as a script, as a module, or when
    # packaged by PyInstaller.
    import importlib

    # If running as a frozen PyInstaller exe, ensure the temporary
    # extraction folder is on sys.path so bundled modules are importable.
    if getattr(sys, "frozen", False):
        meipass = getattr(sys, "_MEIPASS", None)
        if meipass and meipass not in sys.path:
            sys.path.insert(0, meipass)

    errors = []
    # 1) Prefer direct import and calling `main()` when possible.
    try:
        mod = importlib.import_module("desktop_py.ui.pyside_main")
        if hasattr(mod, "main"):
            return mod.main()
    except Exception as e:
        errors.append(f"try 1 importlib.import_module('desktop_py.ui.pyside_main') error: {e}")
        import traceback
        errors.append(traceback.format_exc())

    # 2) Next try runpy to execute as a package module (works for python -m).
    try:
        return runpy.run_module("desktop_py.ui.pyside_main", run_name="__main__")
    except Exception as e:
        errors.append(f"try 2 runpy.run_module('desktop_py.ui.pyside_main') error: {e}")

    # 3) Try alternative import paths that may be present inside a frozen
    # bundle: `ui.pyside_main` or top-level `pyside_main`.
    for alt in ("ui.pyside_main", "pyside_main"):
        try:
            mod = importlib.import_module(alt)
            if hasattr(mod, "main"):
                return mod.main()
            return runpy.run_module(alt, run_name="__main__")
        except Exception as e:
            errors.append(f"try 3 {alt} error: {e}")
            continue

    # 4) Fallback: run the file directly from the filesystem. This helps in
    # cases where imports are not available as a package (or when running
    # from source). Try paths relative to this file and to the PyInstaller
    # extraction folder if present.
    candidates = []
    try:
        candidates.append(Path(__file__).resolve().parent / "ui" / "pyside_main.py")
    except Exception:
        pass
    if getattr(sys, "frozen", False):
        meipass = getattr(sys, "_MEIPASS", None)
        if meipass:
            candidates.append(Path(meipass) / "ui" / "pyside_main.py")

    for p in candidates:
        try:
            if p and p.exists():
                return runpy.run_path(str(p), run_name="__main__")
        except Exception:
            continue

    # If we reach here, provide helpful diagnostics and raise ImportError.
    print("Failed to locate or run 'desktop_py.ui.pyside_main'. sys.path:")
    for i, p in enumerate(sys.path[:20]):
        print(i, p)
    print("frozen:", getattr(sys, "frozen", False))
    print("_MEIPASS:", getattr(sys, "_MEIPASS", None))
    err_str = "\n".join(errors)
    raise ImportError(f"Could not import or execute desktop_py.ui.pyside_main. Details:\n{err_str}")

def _run_tk_main() -> None:
    try:
        # Import the backed-up tkinter main and call its main()
        from desktop_py.main_tk import main as tk_main

        tk_main()
    except Exception as exc:
        # If import fails (common in frozen bundles), try running the
        # `main_tk.py` file directly. If that also fails, write diagnostics
        # to a log file and show a simple OS-level message box so the
        # end-user can see what went wrong even for windowed exes.
        try:
            p = Path(__file__).resolve().parent / "main_tk.py"
            if p.exists():
                return runpy.run_path(str(p), run_name="__main__")
        except Exception:
            pass

        repo_root = Path(__file__).resolve().parent.parent
        log_path = repo_root / "desktop_py_launch_error.txt"
        with open(log_path, "w", encoding="utf-8") as f:
            f.write("Failed to start tkinter main:\n")
            traceback.print_exc(file=f)
            f.write("\nsys.path:\n")
            for p in sys.path:
                f.write(str(p) + "\n")
            f.write("\nfrozen: %r\n" % getattr(sys, "frozen", False))
            f.write("_MEIPASS: %r\n" % getattr(sys, "_MEIPASS", None))

        msg = f"Failed to start application. See log: {log_path}"
        try:
            ctypes.windll.user32.MessageBoxW(0, str(msg), "CallAdminDesktop", 0x10)
        except Exception:
            print(msg)
        # Do not raise here; if tkinter fallback is unavailable, exit gracefully.
        return


def main() -> None:
    try:
        _run_pyside_main()
    except Exception as exc:
        print("PySide6 UI failed to start, falling back to tkinter:\n", exc)
        _run_tk_main()


if __name__ == "__main__":
    main()
