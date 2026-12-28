import hashlib
import shutil

import pytest

from astra_daemon.tools import Workspace, shell_exec


@pytest.fixture
def workspace(cfg):
    ws = Workspace(cfg)
    folder = ws.root / "project"
    folder.mkdir()
    (folder / "data.txt").write_text("b:2\na:1\na:1\n")
    (folder / "other").write_text("a:1\n")
    return ws


@pytest.mark.parametrize(("command", "expected"), [
    ("stat data.txt", "data.txt"),
    ("find . -maxdepth 1 -type f -name '*.txt'", "data.txt"),
    ("find . -path './data.txt'", "./data.txt"),
    ("grep -in 'a:1' data.txt", "2:a:1"),
    ("grep -vF /no/match data.txt", "b:2"),
    ("sort data.txt", "a:1\na:1\nb:2\n"),
    ("uniq data.txt", "b:2\na:1\n"),
    ("cut -d : -f 2 data.txt", "2\n1\n1\n"),
    ("cut -d: -f1 data.txt", "b\na\na\n"),
    ("tr a-z A-Z", ""),
    ("diff data.txt data.txt", ""),
    ("du -sh .", "project"),
    ("realpath data.txt", "/project/data.txt"),
    ("basename ./data.txt .txt", "data\n"),
    ("dirname sub/file", "sub\n"),
    ("sha256sum other", hashlib.sha256(b"a:1\n").hexdigest()),
    ("file data.txt", "text"),
    ("head -n 1 data.txt", "b:2\n"),
    ("tail -n 1 data.txt", "a:1\n"),
    pytest.param("rg -n a:1 .", "2:a:1", marks=pytest.mark.skipif(not shutil.which("rg"), reason="no rg")),
])
async def test_workspace_commands(workspace, command, expected):
    result = await shell_exec(workspace, {"command": command, "cwd": "project"})
    assert result["returncode"] == 0, result
    assert expected in result["stdout"]


@pytest.mark.parametrize("command", ["cp", "mv"])
@pytest.mark.parametrize("target", ["out", "out/copy"])
async def test_transfer(workspace, command, target):
    folder = workspace.root / "project"
    (folder / "out").mkdir()
    result = await shell_exec(workspace, {"command": f"{command} other {target}", "cwd": "project"})
    assert result["returncode"] == 0, result
    assert (folder / ("out/other" if target == "out" else target)).read_text() == "a:1\n"
    assert (folder / "other").exists() == (command == "cp")


@pytest.mark.parametrize("command", [
    "stat /etc/passwd", "du ../", "realpath link/secret", "grep pattern link", "find link -name x",
    "echo x; pwd", "echo x | cat", "echo x && pwd", "echo x > out", "echo $(pwd)", "echo `pwd`",
    "echo x\npwd", "find . -exec pwd", "find . -execdir pwd", "find . -ok pwd", "find . -delete",
    "find . -fprint out", "find . -fprintf out x", "find . -fls out", "find -L .", "find -H .",
    "find . -newer other", "sort -o out other", "sort --output=out other", "grep -f other data.txt",
    "grep pattern -f other", "rg --pre cat other", "rg --hostname-bin cat other", "rg -L pattern .",
    "diff --from-file=link other", "diff . other", "sha256sum -c other", "file -f other",
    "uniq other out", "tr a b other", "tr -d a other", "cut -d : -f 1 link", "head -n 1 link", "tail -n link other",
    "cp -t /tmp other", "mv other ../out", "cp other link", "mv link other", "cp other out",
    "mv other out", "cp other out/other", "mv other out/other", "rm other", "unknown other",
])
def test_rejected(workspace, command):
    folder = workspace.root / "project"
    (folder / "link").symlink_to(workspace.root.parent)
    (folder / "out").mkdir()
    (folder / "out/other").symlink_to(workspace.root.parent / "secret")
    with pytest.raises(PermissionError):
        workspace.command({"command": command, "cwd": "project"})
