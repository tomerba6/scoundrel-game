"""Tests for readme_figures.py, on a small made-up project.

Run: python -m unittest discover .github/scripts
"""
import contextlib
import io
import tempfile
import unittest
from pathlib import Path

import readme_figures
from coverage_badge import GATED

BEFORE = "# Game\n\nIntro, 50% done.\n\n"
AFTER = "\n\nMore text with 762 in it.\n"
README = f"{BEFORE}{readme_figures.START}\nold figures\n{readme_figures.END}{AFTER}"


def counters(line, branch=None):
    text = f'<counter type="LINE" missed="{line[0]}" covered="{line[1]}"/>'
    if branch:
        text += f'<counter type="BRANCH" missed="{branch[0]}" covered="{branch[1]}"/>'
    return text


def package(name, body):
    return f'<package name="com/tomer/scoundrel/{name}">{body}</package>'


SCREENS = package("screens", (
    f'<sourcefile name="Beats.java">{counters((1, 9), (1, 3))}</sourcefile>'
    f'<sourcefile name="Labels.java">{counters((0, 10), (0, 4))}</sourcefile>'
    f'<sourcefile name="GameScreen.java">{counters((99, 1), (10, 0))}</sourcefile>'
    + counters((100, 20), (11, 7))))


class ReadmeFigures(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        root = Path(folder.name)
        self.xml, self.results, self.screens, self.readme = (
            root / "report.xml", root / "results", root / "screens", root / "README.md")
        self.results.mkdir()
        self.screens.mkdir()
        self.report({name: counters((1, 99), (1, 3)) for name in GATED})
        self.suite("A", tests=5)
        self.suite("B", tests=7)
        for name, text in (("Beats", "class Beats {}"), ("Labels", "class Labels {}"),
                           ("GameScreen", "import com.badlogic.gdx.Screen;\nclass GameScreen {}"),
                           ("package-info", "/** @see com.badlogic.gdx.Screen */")):
            (self.screens / f"{name}.java").write_text(text, encoding="utf-8")
        self.write_readme(README)

    def report(self, packages):
        body = "".join(package(name, text) for name, text in packages.items())
        self.xml.write_text(f'<report name="core">{body}{SCREENS}</report>', encoding="utf-8")

    def suite(self, name, tests, failures=0, errors=0):
        (self.results / f"TEST-{name}.xml").write_text(
            f'<testsuite name="{name}" tests="{tests}" failures="{failures}" errors="{errors}"/>',
            encoding="utf-8")

    def write_readme(self, text):
        self.readme.write_bytes(text.encode("utf-8"))

    def run_script(self):
        with contextlib.redirect_stdout(io.StringIO()):
            readme_figures.main([str(p) for p in (self.xml, self.results, self.screens, self.readme)])
        return self.readme.read_bytes().decode("utf-8")

    def assert_refuses(self, reason):
        before = self.readme.read_bytes()
        with self.assertRaises(SystemExit) as stopped:
            self.run_script()
        self.assertIn(reason, str(stopped.exception))
        self.assertEqual(self.readme.read_bytes(), before, "a refused run must leave the README alone")

    def test_only_the_text_between_the_markers_changes(self):
        after = self.run_script()
        self.assertTrue(after.startswith(BEFORE + readme_figures.START))
        self.assertTrue(after.endswith(readme_figures.END + AFTER))
        self.assertNotIn("old figures", after)

    def test_blank_lines_keep_the_markers_out_of_the_table(self):
        after = self.run_script()
        self.assertIn(f"{readme_figures.START}\n\n**", after)
        self.assertIn(f"|\n\n{readme_figures.END}", after)

    def test_a_second_run_changes_nothing(self):
        self.assertEqual(self.run_script(), self.run_script())

    def test_the_tests_of_every_result_file_are_added_up(self):
        self.assertIn("**12 tests**", self.run_script())

    def test_the_headline_coverage_is_the_badges_figure(self):
        self.report({name: counters((0, 100), (0, 1)) for name in GATED} | {"rules": counters((60, 40))})
        self.assertIn("**90.0% line coverage**", self.run_script())

    def test_every_gated_package_has_a_row(self):
        self.report({name: counters((1, 99), (1, 3)) for name in GATED} | {"rules": counters((2, 226), (5, 67))})
        after = self.run_script()
        self.assertIn("| `rules` | 99.1% | 93.1% |", after)
        for name in GATED - {"rules"}:
            self.assertIn(f"| `{name}` | 99.0% | 75.0% |", after)

    def test_a_package_without_branches_says_so(self):
        self.report({name: counters((1, 99), (1, 3)) for name in GATED} | {"model": counters((0, 5))})
        self.assertIn("| `model` | 100.0% | n/a |", self.run_script())

    def test_screens_is_split_by_libgdx_and_package_info_is_not_a_class(self):
        after = self.run_script()
        self.assertIn("| `screens`: 2 classes without libGDX | 95.0% | 87.5% |", after)
        self.assertIn("| `screens`: 1 class that needs libGDX | 1.0% | 0.0% |", after)

    def test_missing_repeated_or_swapped_markers_are_refused(self):
        start, end = readme_figures.START, readme_figures.END
        for text in ("no markers", f"{start}\nno end", f"no start\n{end}", f"{end}\n{start}",
                     f"{README}{start}\n{end}"):
            with self.subTest(text):
                self.write_readme(text)
                self.assert_refuses("figures:start")

    def test_a_gated_package_missing_from_the_report_is_refused(self):
        self.report({name: counters((1, 99)) for name in GATED - {"audio"}})
        self.assert_refuses("audio")

    def test_no_test_results_is_refused(self):
        for file in self.results.iterdir():
            file.unlink()
        self.assert_refuses("no test results")

    def test_failing_tests_are_refused(self):
        self.suite("C", tests=3, failures=1, errors=1)
        self.assert_refuses("2 of 15 tests failed")


if __name__ == "__main__":
    unittest.main()
