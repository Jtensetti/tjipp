"""Copy only the named, anonymous XCTest attachments. Never resize or retouch."""
import argparse
import json
from pathlib import Path
import shutil
import struct

SIZES = {"medium": {(1179, 2556), (1206, 2622)}, "large": {(1320, 2868)}}
NAMES = ("01-Mitt-ID", "02-Legitimera", "03-Utseende")


def export(shots, destination, display):
    selected = {}
    for test in json.loads((shots / "manifest.json").read_text()):
        for attachment in test["attachments"]:
            title = attachment.get("suggestedHumanReadableName", "")
            for name in NAMES:
                if not title.startswith("Tjipp-Store-" + name):
                    continue
                source = shots / Path(attachment["exportedFileName"]).name
                with source.open("rb") as png:
                    header = png.read(26)
                if (len(header) != 26 or header[:8] != b'\x89PNG\r\n\x1a\n'
                        or struct.unpack(">II", header[16:24]) not in SIZES[display]
                        or header[25] != 2):
                    raise ValueError(f"Expected an RGB PNG for {display} iPhone")
                if name in selected:
                    raise ValueError(f"Duplicate store screenshot {name}")
                selected[name] = source
    if missing := set(NAMES) - selected.keys():
        raise ValueError("Missing store screenshots: " + ", ".join(sorted(missing)))
    output = destination / display
    output.mkdir(parents=True)
    for name in NAMES:
        shutil.copyfile(selected[name], output / (name + ".png"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("shots", type=Path)
    parser.add_argument("destination", type=Path)
    parser.add_argument("display", choices=SIZES)
    options = parser.parse_args()
    export(options.shots, options.destination, options.display)
