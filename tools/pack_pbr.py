# Pack LuminaPBR labPBR maps into GPU-ready RGBA8 pairs, first animation frame.
from pathlib import Path
from zipfile import ZipFile
from PIL import Image

root = Path(__file__).resolve().parents[1]
assets = root / 'src/main/resources/assets/luminavk'
with ZipFile(root.parent / 'LuminaPBR/dist/LuminaPBR.zip') as pack, \
        (assets / 'tiles.bin').open('wb') as data, \
        (assets / 'tiles.properties').open('w') as index:
    tile = 0
    for name in sorted(pack.namelist()):
        if '/textures/block/' not in name or not name.endswith('_s.png'):
            continue
        normal = name[:-6] + '_n.png'
        if normal not in pack.namelist():
            continue
        maps = [Image.open(pack.open(f)).convert('RGBA') for f in (normal, name)]
        if any(m.width != 64 or m.height < 64 for m in maps):
            continue
        tile += 1
        index.write(f'{Path(name).name[:-6]}={tile}\n')
        for m in maps:
            data.write(m.tobytes()[:16384])
    print(tile)
