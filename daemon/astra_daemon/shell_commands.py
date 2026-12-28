"""Validate workspace command arguments before passing them directly to exec."""

import re
import shutil

# Only short flags that consume no arguments belong here. Options with values
# must be parsed separately so they cannot change which operands are paths.
FLAGS = {
    "cat": "AbEnstTv",
    "head": "qv",
    "tail": "qv",
    "wc": "clmwL",
    "ls": "alhnpSrt",
    "mkdir": "p",
    "touch": "",
    "stat": "",
    "grep": "EFHchilnovwx",
    "sort": "bdfghinruV",
    "uniq": "cdiu",
    "cut": "s",
    "tr": "cCds",
    "diff": "abBiqsuw",
    "du": "ahks",
    "realpath": "e",
    "basename": "",
    "dirname": "",
    "sha256sum": "bt",
    "file": "bi",
    "cp": "nv",
    "mv": "nv",
}
if shutil.which("rg"):
    FLAGS["rg"] = "FHcilnovwx"

LITERAL_COMMANDS = {"echo", "printf", "sleep", "true", "false", "pwd"}
COMMANDS = set(FLAGS) | LITERAL_COMMANDS | {"find"}
FIND_VALUES = {
    "-name": r".+",
    "-iname": r".+",
    "-path": r".+",
    "-type": r"[bcdflps]",
    "-maxdepth": r"[0-9]+",
    "-mindepth": r"[0-9]+",
    "-size": r"[+-]?[0-9]+[bcwkMG]?",
}


def find_args(args, resolve):
    start = args.pop(0) if args and not args[0].startswith("-") else "."
    # Keep the validated relative spelling for -path matches and printed names.
    resolve(start)
    if start in {"!", "(", ")"}:
        raise PermissionError("Expected find starting path")
    if len(args) % 2:
        raise PermissionError("Expected find predicate and value")
    for predicate, value in zip(args[::2], args[1::2]):
        if predicate not in FIND_VALUES or not re.fullmatch(FIND_VALUES[predicate], value):
            raise PermissionError("Unsupported find predicate")
    return [start, *args]


def command_args(name, args, resolve):
    if name in LITERAL_COMMANDS:
        return args
    if name == "find":
        return find_args(args, resolve)

    options = []
    while args and args[0].startswith("-"):
        flag = args.pop(0)
        if name in {"head", "tail"} and re.fullmatch(r"-[nc]?[0-9]+", flag):
            options.append(flag)
        elif name in {"head", "tail"} and flag in {"-n", "-c"} and args and re.fullmatch(r"[0-9]+", args[0]):
            options.extend([flag, args.pop(0)])
        elif name == "cut" and flag[:2] in {"-d", "-f", "-c", "-b"}:
            value = flag[2:] or (args.pop(0) if args else "")
            if not re.fullmatch(r"." if flag.startswith("-d") else r"[0-9,-]+", value):
                raise PermissionError("Invalid cut option value")
            options.extend([flag[:2], value])
        elif len(flag) > 1 and all(c in FLAGS[name] for c in flag[1:]):
            options.append(flag)
        else:
            raise PermissionError("Unsupported option")

    if any(arg.startswith("-") for arg in args):
        raise PermissionError("Options must precede operands")
    if name == "tr":
        flags = "".join(options)
        counts = (1, 2) if "s" in flags else (1,) if "d" in flags else (2,)
        if len(args) not in counts:
            raise PermissionError("Expected tr sets only")
        return options + args
    if name in {"grep", "rg"}:
        if not args:
            raise PermissionError("Expected search pattern")
        options.extend(["-e", args.pop(0)])
        if name == "rg":
            # Never load ignore files or configuration from the workspace or its parents.
            options.extend(["--no-ignore", "--no-config"])
            if not args:
                args.append(".")
    if name in {"basename", "dirname"}:
        if not 1 <= len(args) <= (2 if name == "basename" else 1):
            raise PermissionError("Expected path and optional basename suffix")
        resolve(args[0])
        return args

    paths = [resolve(arg) for arg in args]
    if name == "uniq" and len(paths) > 1:
        raise PermissionError("uniq output files are disabled")
    if name == "diff" and (len(paths) != 2 or not all(p.is_file() for p in paths)):
        raise PermissionError("Expected two regular files")
    if name in {"cp", "mv"}:
        if len(paths) != 2 or not paths[0].is_file():
            raise PermissionError("Expected one regular source file and a destination")
        # Validate the implicit target too, then prevent further directory expansion.
        if paths[1].is_dir():
            paths[1] = resolve(args[1] + "/" + paths[0].name)
        options.append("-T")
    return options + [str(p) for p in paths]
