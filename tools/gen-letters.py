"""Turns the letters "uncira" of Plus Jakarta Sans ExtraBold into outlines for the logo. Called by tools/gen-fonts.sh with the original font."""
import json, sys
from fontTools.pens.recordingPen import DecomposingRecordingPen
from fontTools.ttLib import TTFont
from fontTools.varLib import instancer

font = instancer.instantiateVariableFont(TTFont(sys.argv[1]), {'wght': 800})
cmap, glyphs = font.getBestCmap(), font.getGlyphSet()


def number(v): return f'{v:.1f}'.rstrip('0').rstrip('.').replace('-0', '0') if abs(v) < .05 else f'{v:.1f}'.rstrip('0').rstrip('.')
def point(p): return f'{number(p[0])} {number(-p[1])}'


letters = {}
for letter in 'uncira':
    pen = DecomposingRecordingPen(glyphs)
    glyphs[cmap[ord(letter)]].draw(pen)
    path = ''
    for step, points in pen.value:
        if step == 'moveTo': path += 'M' + point(points[0])
        elif step == 'lineTo': path += 'L' + point(points[0])
        elif step == 'closePath': path += 'z'
        elif step == 'qCurveTo':  # TrueType leaves out the points halfway between two control points
            for i in range(len(points) - 1):
                last = i == len(points) - 2
                end = points[i + 1] if last else tuple((points[i][k] + points[i + 1][k]) / 2 for k in (0, 1))
                path += f'Q{point(points[i])} {point(end)}'
        else: raise SystemExit(f'unexpected step {step}')
    letters[letter] = {'advance': glyphs[cmap[ord(letter)]].width, 'path': path}
about = 'Outlines of Plus Jakarta Sans ExtraBold (SIL OFL 1.1), y down, baseline at 0. Written by tools/gen-fonts.sh. Do not edit.'
json.dump({'about': about, 'capHeight': font['OS/2'].sCapHeight, 'letters': letters}, open(sys.argv[2], 'w'), indent=2)
open(sys.argv[2], 'a').write('\n')
