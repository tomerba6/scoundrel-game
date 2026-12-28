"""Write the test and coverage figures into the README, between its two markers.

Figures typed by hand go stale and nothing notices, so CI measures them after every merge to
main and writes them here, next to the badge. Only the text between the markers is touched.
Anything that would make the figures wrong or incomplete stops the script and leaves the README
as it was.

Usage: readme_figures.py <jacoco-xml> <test-results-dir> <screens-source-dir> <readme>
"""
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

from coverage_badge import GATED, engine_line_coverage

START = "<!-- figures:start (written by .github/scripts/readme_figures.py, don't edit) -->"
END = "<!-- figures:end -->"

# The same text match CoverageGateTest uses to tell pure code from libGDX code.
LIBGDX = "com.badlogic.gdx"


def count_tests(results_dir):
    """The number of tests in the result files, which only exist if the tests really ran."""
    suites = [ET.parse(file).getroot() for file in sorted(Path(results_dir).glob("*.xml"))]
    tests = sum(int(suite.get("tests")) for suite in suites)
    failed = sum(int(suite.get(kind)) for suite in suites for kind in ("failures", "errors"))
    if tests == 0:
        raise SystemExit(f"no test results in {results_dir}")
    if failed:
        raise SystemExit(f"{failed} of {tests} tests failed, so the README was left alone")
    return tests


def ratio(elements, kind):
    """The coverage of these elements together, such as "99.1%"."""
    missed = covered = 0
    for element in elements:
        # Direct children only: the counters nested in classes and methods repeat the same lines.
        for counter in element.findall("counter"):
            if counter.get("type") == kind:
                missed += int(counter.get("missed"))
                covered += int(counter.get("covered"))
    return f"{100 * covered / (missed + covered):.1f}%" if missed + covered else "n/a"


def row(name, elements):
    return f"| {name} | {ratio(elements, 'LINE')} | {ratio(elements, 'BRANCH')} |"


def screens_rows(package, source_dir):
    """The screens package in two rows, because only its libGDX-free half can be unit-tested."""
    pure, bound = set(), set()
    for file in Path(source_dir).glob("*.java"):
        if file.name != "package-info.java":
            (bound if LIBGDX in file.read_text(encoding="utf-8") else pure).add(file.name)
    files = package.findall("sourcefile")

    def half(names, one, many):
        label = f"`screens`: {len(names)} {one if len(names) == 1 else many}"
        return row(label, [file for file in files if file.get("name") in names])

    return [half(pure, "class without libGDX", "classes without libGDX"),
            half(bound, "class that needs libGDX", "classes that need libGDX")]


def figures(xml_path, results_dir, screens_dir):
    packages = {p.get("name").split("/")[-1]: p for p in ET.parse(xml_path).getroot().findall("package")}
    missing = sorted((GATED | {"screens"}) - set(packages))
    if missing:
        raise SystemExit(f"the coverage report has no package {', '.join(missing)}")
    return "\n".join([
        f"**{count_tests(results_dir)} tests**, and **{engine_line_coverage(xml_path):.1f}% line coverage** "
        "of the gated packages together.",
        "",
        "| Package | Line | Branch |",
        "|---|---|---|",
        *(row(f"`{name}`", [packages[name]]) for name in sorted(GATED)),
        *screens_rows(packages["screens"], screens_dir),
    ])


def replace_block(readme, block):
    if readme.count(START) != 1 or readme.count(END) != 1 or readme.index(START) > readme.index(END):
        raise SystemExit(f"the README needs exactly one {START} followed by one {END}")
    before, rest = readme.split(START)
    return f"{before}{START}\n\n{block}\n\n{END}{rest.split(END)[1]}"


def main(args):
    xml_path, results_dir, screens_dir, readme_path = args
    block = figures(xml_path, results_dir, screens_dir)
    # Bytes in and out, so line endings outside the block are never converted.
    readme = Path(readme_path)
    text = replace_block(readme.read_bytes().decode("utf-8"), block)
    readme.write_bytes(text.encode("utf-8"))
    print(block)


if __name__ == "__main__":
    main(sys.argv[1:])
