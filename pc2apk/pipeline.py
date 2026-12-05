"""Top-level pipeline: analyze -> convert or build from scratch -> zip. Fully offline."""
import os
import shutil
import tempfile

from . import analyzer, converter as C, scratch


def run(src, out, mode="auto", name=None, max_mb=300):
    """mode: analyze | auto | scratch. Returns a text report."""
    work = tempfile.mkdtemp(prefix="pc2apk_")
    try:
        root = analyzer.prepare_source(src, work)
        a = analyzer.analyze(root)
        report = [analyzer.format_report(a)]
        if mode == "analyze":
            return "\n".join(report)

        out = os.path.abspath(out)
        if out == root or out.startswith(root + os.sep):
            raise RuntimeError("Output folder must be outside the game folder.")
        title = name or os.path.basename(os.path.normpath(
            src if os.path.isdir(src) else os.path.splitext(src)[0])) or "Game"
        route = "scratch" if mode == "scratch" else a["route"]
        proj = C.unique_dir(os.path.join(out, C.safe_file(title)))
        os.makedirs(proj)
        max_bytes = int(max_mb) * 1048576

        if route == "webview":
            notes = C.convert_web(a, proj, title, max_bytes, scratch.detect_controls(root, a["assets"]["data"]))
        elif route in ("direct", "partial"):
            notes = C.convert_python(a, proj, title, max_bytes)
        else:
            notes = scratch.build_scratch(a, proj, title, max_bytes)
        zip_path = C.zip_dir(proj, proj + "_project.zip")

        report.append("")
        report.append("== RESULT (%s) ==" % route)
        report.extend("- " + n for n in notes)
        report.append("Project: " + proj)
        report.append("ZIP    : " + zip_path)
        report.append("Next   : upload the project to GitHub -> Actions -> Build APK.")
        if a["route"] == "partial" and mode != "scratch":
            report.append("Tip    : if the Python conversion fails, run SCRATCH to rebuild from assets.")
        return "\n".join(report)
    finally:
        shutil.rmtree(work, ignore_errors=True)
