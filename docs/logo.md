# The logo

A letter K whose upper arm is a key. The symbol is also the first letter of the name, so the name is written with the symbol and then "uncira".

`tools/gen-logo.mjs` holds the numbers and writes every file from them. Do not redraw the logo by hand.

## Geometry

The symbol sits on a grid of 64 by 64 units and fills the square from 4 to 60.

- Every corner is on a multiple of 4. Every line is horizontal, vertical or at 45 degrees.
- Stem: from (4, 4) to (16, 60), so 12 wide.
- Ring: two circles around (48, 16), with radius 12 and 4.
- Shaft: at 45 degrees between the lines x + y = 56 and x + y = 72. Its middle runs through the centre of the ring.
- Leg: at 45 degrees, from the shaft to the baseline.

`scripts/check.sh` fails when a corner leaves the grid, a line has another angle, or a file is out of date.

The letters are Plus Jakarta Sans ExtraBold as outlines, with the height of the symbol. Their stems are 11.3 wide, next to 12 in the symbol.

## Files

| File in `design/logo/` | For |
|---|---|
| `kuncira.svg`, `kuncira-dark.svg` | The name, on light and dark backgrounds |
| `symbol.svg`, `symbol-dark.svg` | The symbol alone |
| `kuncira-mono.svg`, `symbol-mono.svg` | One colour, for print or a stamp |
| `app-icon.svg` | A square icon for app stores |
| `parts.json` | The stem, the shaft, the leg, the ring and each letter by themselves, for animations |

## Use

- Keep at least 12 units of empty space around it, the width of the stem.
- The smallest size is 16 pixels for the symbol and 20 pixels of height for the name.
- Use only the colours in the files. On green, the symbol is brass and the letters are white.
- Do not turn, stretch, outline or shadow it.

The key of an account, described in [account-key.md](account-key.md), is something else. It has a different shape for every address, and it never replaces the logo.
