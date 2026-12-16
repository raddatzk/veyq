"""A Compose override file read and written with its `!override` tag kept.

Compose MERGES a sequence an override file gives: lane L1's overlay naming Traefik's ports would publish them beside the
recipe's. `!override` replaces the recipe's instead (docs.docker.com/reference/compose-file/merge), and PyYAML knows no
such tag: `yaml.safe_load` raises on the file. The lanes and the two harnesses that derive an override file from the
overlay read and write it through here, so the tag is in the file they write too — dropped, the recipe's ports would be
back with no error at all. `validate_image_pins.py` reads every tracked YAML file through it, the overlay among them.
Held by `stack_lane_selftest.py`.
"""
from __future__ import annotations

from typing import Any

import yaml

OVERRIDE = "!override"


class Override(list):
    """A sequence that replaces the recipe's instead of being merged into it."""


class _Loader(yaml.SafeLoader):
    pass


class _Dumper(yaml.SafeDumper):
    pass


_Loader.add_constructor(OVERRIDE, lambda loader, node: Override(loader.construct_sequence(node, deep=True)))
_Dumper.add_representer(Override, lambda dumper, data: dumper.represent_sequence(OVERRIDE, data))


def load(text: str) -> Any:
    return yaml.load(text, Loader=_Loader)  # noqa: S506 - a SafeLoader that knows one more tag


def load_all(text: str) -> Any:
    return yaml.load_all(text, Loader=_Loader)  # noqa: S506 - as `load`


def dump(doc: Any) -> str:
    return yaml.dump(doc, Dumper=_Dumper, sort_keys=False)
