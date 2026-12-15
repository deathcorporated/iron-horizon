#!/usr/bin/env python3
"""Original Chepukha art. Pillow/NumPy are tools for editing art, not mod dependencies.

Run with --write to regenerate the checked-in assets, --check to verify them,
or --preview NEW.png to render a turntable-style sheet (no Minecraft process).
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass
from io import BytesIO
from pathlib import Path
import math
import random

from PIL import Image, ImageDraw, ImageFont
import numpy as np

HERE = Path(__file__).resolve().parents[1]
ASSET = HERE / "src/main/resources/assets/ironhorizon_titi/textures"
JAVA = HERE / "src/main/java/net/ironhorizon/titi/client/TitiGeometry.java"
ATLAS, PIXEL_SCALE = 128, 2


@dataclass(frozen=True)
class Box:
    origin: tuple[float, float, float]
    size: tuple[int, int, int]
    fur: str


@dataclass(frozen=True)
class Part:
    name: str
    parent: str
    pivot: tuple[float, float, float]
    turn: tuple[float, float, float]
    boxes: tuple[Box, ...]


def B(x, y, z, w, h, d, fur):
    return Box((x, y, z), (w, h, d), fur)


def P(name, parent, pivot, *boxes, turn=(0, 0, 0)):
    return Part(name, parent, pivot, turn, boxes)


PARTS = (
    P("body", "root", (0, 15.7, 0),
      B(-4, -3.8, -4.9, 8, 8, 13, "coat"),
      B(-3.5, -4.4, -6.5, 7, 9, 4, "chest"),
      B(-3.5, -3.0, 4.7, 7, 7, 5, "hips")),
    P("head", "body", (0, -3.3, -5.7),
      B(-5, -4.5, -4.05, 10, 7, 7, "head"),
      B(-5.65, -1.65, -4.2, 3, 4, 4, "cheek"),
      B(2.65, -1.65, -4.2, 3, 4, 4, "cheek"),
      B(-4.5, -0.48, -5.45, 9, 4, 3, "jaw"),
      B(-2.2, -5.0, 0.6, 4, 1, 2, "tuft")),
    P("left_ear", "head", (-3.27, -4.23, -0.8),
      B(-1.5, -2.95, -1.0, 3, 4, 2, "ear"),
      B(-1.5, -4.15, -0.82, 2, 2, 2, "ear_tip"),
      turn=(-0.12, -0.08, -0.23)),
    P("right_ear", "head", (3.27, -4.23, -0.8),
      B(-1.5, -2.95, -1.0, 3, 4, 2, "ear"),
      B(-0.5, -4.15, -0.82, 2, 2, 2, "ear_tip"),
      turn=(-0.12, 0.08, 0.23)),
    P("front_left", "root", (-2.83, 17, -4.6),
      B(-1.5, -1.55, -1.5, 3, 7, 3, "leg"),
      B(-1.52, 4.98, -2.05, 3, 2, 4, "paw")),
    P("front_right", "root", (2.83, 17, -4.6),
      B(-1.5, -1.55, -1.5, 3, 7, 3, "leg"),
      B(-1.48, 4.98, -2.05, 3, 2, 4, "paw")),
    P("rear_left", "root", (-2.9, 17, 5.4),
      B(-1.5, -2.1, -2.0, 3, 6, 5, "haunch"),
      B(-1.41, 2.9, -1.25, 3, 4, 3, "leg"),
      B(-1.5, 5.0, -2.12, 3, 2, 4, "paw")),
    P("rear_right", "root", (2.9, 17, 5.4),
      B(-1.5, -2.1, -2.0, 3, 6, 5, "haunch"),
      B(-1.59, 2.9, -1.25, 3, 4, 3, "leg"),
      B(-1.5, 5.0, -2.12, 3, 2, 4, "paw")),
    P("tail", "body", (0, -2.25, 8.15),
      B(-1.5, -1.5, -1.05, 3, 3, 6, "tail"), turn=(0.60, 0.10, 0)),
    P("tail_middle", "tail", (0, 0, 4.50),
      B(-1.5, -1.5, -0.75, 3, 3, 6, "tail"), turn=(0.51, 0.11, 0.04)),
    P("tail_tip", "tail_middle", (0, 0, 4.85),
      B(-2, -2, -0.75, 4, 4, 5, "tail_tip"),
      B(-1.08, -1.08, 3.8, 2, 2, 2, "tail_cap"),
      turn=(0.81, 0.15, -0.04)),
)

# Mermaid teal fur, plum cheek tufts and rings, a warm crescent grin.
FUR = {
    "coat": (64, 124, 131), "chest": (69, 137, 141), "hips": (69, 110, 132),
    "head": (71, 134, 139), "cheek": (107, 78, 140), "jaw": (129, 117, 153),
    "tuft": (83, 124, 144), "ear": (70, 94, 123), "ear_tip": (86, 62, 126),
    "leg": (62, 106, 122), "haunch": (78, 106, 132), "paw": (83, 63, 117),
    "tail": (69, 130, 143), "tail_tip": (105, 78, 146), "tail_cap": (121, 102, 166),
}
FACE_SHIFT = {"north": 1.03, "south": 0.91, "east": 0.98, "west": 0.95,
              "top": 1.16, "bottom": 0.77}


def layout():
    """Pack every cuboid's Minecraft UV cross once, with transparent gutters."""
    result = {}
    u, v, row = 1, 1, 0
    for part in PARTS:
        for i, cube in enumerate(part.boxes):
            w, h, d = cube.size
            size_x, size_y = 2 * (w + d), h + d
            if u + size_x + 1 > ATLAS:
                u, v, row = 1, v + row + 2, 0
            if v + size_y + 1 > ATLAS:
                raise ValueError(f"{part.name} exceeds {ATLAS}x{ATLAS} UV atlas")
            result[part.name, i] = (u, v)
            u += size_x + 2
            row = max(row, size_y)
    return result


UV = layout()


def faces(origin, size):
    u, v = origin
    w, h, d = size
    return {
        "north": (u + d, v + d, w, h), "south": (u + 2*d + w, v + d, w, h),
        "west": (u, v + d, d, h), "east": (u + d + w, v + d, d, h),
        "top": (u + d + w, v, w, d), "bottom": (u + d, v, w, d),
    }


def art_face(cube, face, w, h, seed):
    tile = Image.new("RGBA", (w, h))
    glow = Image.new("RGBA", (w, h))
    rng = random.Random(seed)
    color = FUR[cube.fur]
    for y in range(h):
        for x in range(w):
            shade = FACE_SHIFT[face] * (1.035 - 0.14 * y / max(1, h - 1))
            ripple = rng.choice((-3, -1, 0, 0, 1, 3))
            base = color
            if cube.fur in ("tail", "tail_tip") and face not in ("north", "south"):
                pos = (x + .5) / w if face in ("east", "west") else (y + .5) / h
                if .17 <= pos <= .36 or .64 <= pos <= .83:
                    base = (91, 63, 129) if cube.fur == "tail" else (76, 57, 118)
                elif .36 < pos < .45 or .55 < pos < .64:
                    base = (87, 145, 148)
            if cube.fur in ("coat", "hips", "haunch") and face in ("east", "west", "top"):
                # Tapered bands at the shoulder and hip, rather than a solid violet block.
                spread = abs(x - w * .5) / max(1, w)
                if (y + int(4 * spread)) % 10 in (1, 2) and y < h * .7:
                    base = (77, 89, 128)
            tile.putpixel((x, y), tuple(max(0, min(255, round(k * shade + ripple))) for k in base) + (255,))
    d = ImageDraw.Draw(tile)
    e = ImageDraw.Draw(glow)
    if cube.fur == "head" and face == "north":
        # 20x14 actual texture pixels. Eyes sit above the protruding muzzle.
        d.polygon([(2, 0), (5, 0), (7, 2), (5, 2)], fill="#685686")
        d.polygon([(8, 0), (11, 0), (10, 3), (9, 3)], fill="#786496")
        d.polygon([(15, 0), (18, 0), (15, 2), (13, 2)], fill="#685686")
        for a in (2, 12):
            d.line([(a, 4), (a+2, 3), (a+5, 3)], fill="#3e355f")
            d.polygon([(a, 5), (a+1, 4), (a+4, 4), (a+6, 5), (a+5, 7),
                       (a+1, 7)], fill="#14283a")
            d.polygon([(a+1, 5), (a+4, 5), (a+5, 6), (a+4, 7), (a+1, 6)], fill="#8cf5d5")
            d.line([(a+3, 5), (a+3, 7)], fill="#2f5263")
            d.point((a+2, 5), fill="#f1ffe6")
            e.point((a+2, 5), fill=(86, 142, 128, 165))
            e.point((a+1, 6), fill=(34, 87, 75, 112))
        d.point((9, 5), fill="#83b5bc")
    elif cube.fur == "jaw" and face == "north":
        d.polygon([(2, 0), (14, 0), (17, 2), (16, 5), (12, 7), (5, 7), (0, 4)],
                  fill="#a38dad")
        d.polygon([(0, 1), (2, 3), (6, 4), (12, 4), (15, 3), (17, 1), (16, 5),
                   (13, 7), (5, 7), (2, 5)], fill="#30263f")
        d.polygon([(1, 2), (4, 4), (13, 4), (16, 2), (15, 5), (12, 6), (5, 6),
                   (2, 4)], fill="#fce1ac")
        for x in (4, 7, 10, 13):
            d.point((x, 5 if 4 < x < 13 else 4), fill="#af889a")
        d.polygon([(7, 0), (10, 0), (11, 1), (9, 2), (8, 2)], fill="#e69caf")
        d.line([(8, 0), (10, 0)], fill="#ffd1ca")
    elif cube.fur == "cheek" and face in ("north", "west", "east"):
        d.line([(1, 2), (4, 1)], fill="#c19ad3")
        d.line([(0, 4), (4, 3)], fill="#aa80c9")
        d.point((2, 5), fill="#d2a3d8")
    elif cube.fur == "ear" and face == "north":
        d.polygon([(1, 0), (4, 1), (4, 5), (2, 6), (1, 3)], fill="#a577ad")
        d.line([(2, 1), (3, 3)], fill="#d8a2c2")
    elif cube.fur == "chest" and face == "north":
        d.polygon([(3, 1), (10, 1), (12, 4), (10, 11), (7, 14), (3, 10), (1, 5)],
                  fill="#7cacb4")
        d.ellipse((4, 8, 9, 13), fill="#efd5a1")
        d.ellipse((6, 7, 10, 11), fill="#7cacb4")
    elif cube.fur == "paw" and face == "north":
        for x in (1, 3, 5):
            if x < w:
                d.point((x, 2), fill="#b68bc8")
    return tile, glow


def atlases():
    res = ATLAS * PIXEL_SCALE
    color = Image.new("RGBA", (res, res))
    eyes = Image.new("RGBA", (res, res))
    selected = set()
    for part in PARTS:
        for i, cube in enumerate(part.boxes):
            for face, (u, v, w, h) in faces(UV[part.name, i], cube.size).items():
                used = {(x, y) for x in range(u, u+w) for y in range(v, v+h)}
                if selected & used:
                    raise ValueError(f"Overlapping UV face {part.name}/{i}/{face}")
                selected |= used
                uv = tuple(k * PIXEL_SCALE for k in (u, v, w, h))
                tile, glow = art_face(cube, face, uv[2], uv[3], 270 + 3*u + 31*v)
                color.paste(tile, uv[:2])
                eyes.paste(glow, uv[:2])
    if np.count_nonzero(np.asarray(eyes)[..., 3]) != 4:
        raise ValueError("The soft emission mask must be limited to four eye pixels")
    return color, eyes


def java_geometry():
    def floats(values):
        return ", ".join(f"{n:g}F" for n in values)

    lines = [
        "package net.ironhorizon.titi.client;", "",
        "import net.minecraft.client.model.geom.PartPose;",
        "import net.minecraft.client.model.geom.builders.CubeListBuilder;",
        "import net.minecraft.client.model.geom.builders.LayerDefinition;",
        "import net.minecraft.client.model.geom.builders.MeshDefinition;", "",
        "/** Original rig generated by tools/chepukha_art.py. */",
        "final class TitiGeometry {", "    private TitiGeometry() {}", "",
        "    static LayerDefinition createLayer() {",
        "        final var mesh = new MeshDefinition();",
        "        final var root = mesh.getRoot();",
    ]
    vars = {"root": "root"}
    for index, part in enumerate(PARTS):
        var = f"p{index}"
        lines.append(f'        final var {var} = {vars[part.parent]}.addOrReplaceChild("{part.name}",')
        lines.append("                CubeListBuilder.create()")
        for i, box in enumerate(part.boxes):
            u, v = UV[part.name, i]
            final = "," if i == len(part.boxes) - 1 else ""
            lines.append(f"                        .texOffs({u}, {v}).addBox({floats(box.origin + box.size)}){final}")
        if any(part.turn):
            lines.append(f"                PartPose.offsetAndRotation({floats(part.pivot + part.turn)}));")
        else:
            lines.append(f"                PartPose.offset({floats(part.pivot)}));")
        vars[part.name] = var
    lines += [f"        return LayerDefinition.create(mesh, {ATLAS}, {ATLAS});", "    }", "}", ""]
    return "\n".join(lines)


# Vertices carry UVs TL, TR, BR, BL as viewed from the exterior of each face.
SIDES = {
    "north": ((0, 0, -1), (0, 1, 2, 3)), "south": ((0, 0, 1), (5, 4, 7, 6)),
    "west": ((-1, 0, 0), (4, 0, 3, 7)), "east": ((1, 0, 0), (1, 5, 6, 2)),
    "top": ((0, -1, 0), (4, 5, 1, 0)), "bottom": ((0, 1, 0), (3, 2, 6, 7)),
}


def rotation(x, y, z):
    c, s = math.cos, math.sin
    rx = np.array(((1, 0, 0), (0, c(x), -s(x)), (0, s(x), c(x))))
    ry = np.array(((c(y), 0, s(y)), (0, 1, 0), (-s(y), 0, c(y))))
    rz = np.array(((c(z), -s(z), 0), (s(z), c(z), 0), (0, 0, 1)))
    return rz @ ry @ rx


def model_quads(portrait=False, sit=False):
    transforms = {"root": (np.eye(3), np.zeros(3))}
    for part in PARTS:
        r, t = transforms[part.parent]
        angles, pos = list(part.turn), list(part.pivot)
        if sit and part.name == "body":
            pos[1] += 1.15
            angles[0] -= .32
        if sit and part.name == "head":
            angles[0] += .24
        if sit and part.name.startswith("rear_"):
            pos[1] += 2.45
            angles[0] -= 1.02
        if sit and part.name == "tail":
            angles[0] -= .31
        if part.name == "head":
            angles[2] += -.075 if portrait else -.045
        r, t = r @ rotation(*angles), r @ pos + t
        transforms[part.name] = (r, t)
        if portrait and part.name not in ("head", "left_ear", "right_ear"):
            continue
        for i, cube in enumerate(part.boxes):
            x0, y0, z0 = cube.origin
            x1, y1, z1 = np.array(cube.origin) + cube.size
            corners = np.array(((x0,y0,z0), (x1,y0,z0), (x1,y1,z0), (x0,y1,z0),
                                (x0,y0,z1), (x1,y0,z1), (x1,y1,z1), (x0,y1,z1)))
            for side, (normal, indices) in SIDES.items():
                yield corners[list(indices)] @ r.T + t, r @ normal, faces(UV[part.name, i], cube.size)[side]


def render(color, eyes, size, angle, *, sit=False, portrait=False, fill=.87):
    """Project the actual cuboids with orthographic nearest-texel sampling and a depth buffer."""
    tex, emission = np.asarray(color), np.asarray(eyes)
    w, h = size
    camera = np.array(angle, dtype=float)
    camera /= np.linalg.norm(camera)
    right = np.cross((0, -1, 0), camera)
    right /= np.linalg.norm(right)
    down = -np.cross(camera, right)
    basis = np.stack((right, down, camera))
    light = np.array((-.40, -.78, -.48))
    light /= np.linalg.norm(light)
    visible = [(points @ basis.T, normal, uv) for points, normal, uv in model_quads(portrait, sit)
               if normal @ camera > .0001]
    all_xy = np.concatenate([p[:, :2] for p, _, _ in visible])
    lo, hi = all_xy.min(axis=0), all_xy.max(axis=0)
    scale = min(w * fill / (hi[0] - lo[0]), h * fill / (hi[1] - lo[1]))
    shift = np.array((w, h)) / 2 - (hi + lo) / 2 * scale
    depth = np.full((h, w), -np.inf)
    pix = np.zeros((h, w, 4), dtype=np.uint8)
    for points, n, (u0, v0, tw, th) in visible:
        p = points.copy()
        p[:, :2] = p[:, :2] * scale + shift
        xmin, ymin = np.maximum(0, np.floor(p[:, :2].min(axis=0)).astype(int))
        xmax, ymax = np.minimum((w, h), np.ceil(p[:, :2].max(axis=0)).astype(int))
        if xmin >= xmax or ymin >= ymax:
            continue
        ab = p[1] - p[0]
        ad = p[3] - p[0]
        grid_x, grid_y = np.meshgrid(np.arange(xmin, xmax) + .5, np.arange(ymin, ymax) + .5)
        screen = np.stack((grid_x - p[0, 0], grid_y - p[0, 1]), axis=-1)
        uv = screen @ np.linalg.inv(np.array([ab[:2], ad[:2]])).astype(float)
        u, v = uv[..., 0], uv[..., 1]
        z = p[0, 2] + u * ab[2] + v * ad[2]
        row = np.clip((v * th * PIXEL_SCALE).astype(int), 0, th*PIXEL_SCALE - 1) + v0*PIXEL_SCALE
        col = np.clip((u * tw * PIXEL_SCALE).astype(int), 0, tw*PIXEL_SCALE - 1) + u0*PIXEL_SCALE
        sample = tex[row, col]
        shade = 0.80 + 0.25 * max(0, n @ light)
        rgb = np.clip(sample[..., :3] * shade + emission[row, col, :3] * 0.30, 0, 255).astype(np.uint8)
        block = pix[ymin:ymax, xmin:xmax]
        zbuf = depth[ymin:ymax, xmin:xmax]
        good = (u >= 0) & (u < 1) & (v >= 0) & (v < 1) & (z > zbuf) & (sample[..., 3] > 0)
        block[good, :3] = rgb[good]
        block[good, 3] = 255
        zbuf[good] = z[good]
    return Image.fromarray(pix, "RGBA")


def avatar(color, eyes):
    res = 128
    tile = Image.new("RGBA", (res, res))
    d = ImageDraw.Draw(tile)
    d.rounded_rectangle((1, 1, res-2, res-2), 34, fill="#19263c", outline="#9579bf", width=3)
    d.ellipse((13, 12, 111, 111), fill="#274152")
    d.arc((10, 9, 116, 117), 198, 332, fill="#426d7f", width=2)
    d.point((19, 24), fill="#8cf5d5")
    d.point((107, 103), fill="#fce1ac")
    tile.alpha_composite(render(color, eyes, (res, res), (-.18, -.12, -1), portrait=True, fill=.83))
    return tile.resize((64, 64), Image.Resampling.LANCZOS)


def typeface(px, bold=False):
    families = ("DejaVuSans-Bold.ttf", "NotoSans-Bold.ttf") if bold else ("DejaVuSans.ttf", "NotoSans-Regular.ttf")
    for f in families:
        try:
            return ImageFont.truetype(f, px)
        except OSError:
            pass
    return ImageFont.load_default(size=px)


def sheet(color, eyes):
    width, height = 1260, 780
    bg = Image.new("RGBA", (width, height))
    d = ImageDraw.Draw(bg)
    for y in range(height):
        k = y / height
        rgb = tuple(round(a + (b-a)*k) for a,b in zip((22, 26, 48),(17, 42, 51)))
        d.line((0, y, width, y), fill=rgb + (255,))
    for x in range(32, width, 54):
        d.line((x, 142, x, height-74), fill="#253850")
    for y in range(149, height-73, 54):
        d.line((32, y, width-34, y), fill="#253850")
    d.text((53, 32), "IRON HORIZON  /  СПУТНИК", font=typeface(17, True), fill="#8cf5d5")
    d.text((50, 67), "Чепуха", font=typeface(71, True), fill="#edf6fb")
    d.text((410, 88), "Широкая улыбка, полосатый хвост", font=typeface(21), fill="#c2bfdc")
    d.rounded_rectangle((825, 180, 1196, 666), 28, fill="#1e2b45", outline="#496078", width=2)
    d.text((856, 206), "СИДИТ", font=typeface(16, True), fill="#bca1f5")
    d.line((53, 696, 1207, 696), fill="#52778a", width=1)
    d.line((53, 632, 768, 632), fill="#426378", width=1)
    d.text((55, 655), "TEAL / PLUM / MOONLIGHT", font=typeface(16, True), fill="#b9c9de")
    for i, tint in enumerate(("#47868b", "#6b4e8c", "#8cf5d5", "#fce1ac")):
        d.ellipse((360+i*32, 650, 380+i*32, 670), fill=tint)
    d.text((55, 718), "Превью исходной 3D-модели. Не скриншот из игры.", font=typeface(18), fill="#bfd7dc")
    d.text((1000, 717), "CHEPUKHA • 1.21.1", font=typeface(16, True), fill="#8cf5d5")
    # Render only authored cuboids. This never loads Minecraft.
    bg.alpha_composite(render(color, eyes, (745, 520), (-.77, -.40, -1), fill=.89), (58, 143))
    bg.alpha_composite(render(color, eyes, (362, 362), (-.37, -.25, -1), sit=True, fill=.87), (829, 263))
    return bg


def png(image):
    buffer = BytesIO()
    image.save(buffer, "PNG", optimize=True)
    return buffer.getvalue()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--write", action="store_true", help="Regenerate checked-in rig and PNGs")
    parser.add_argument("--check", action="store_true", help="Check pixel and rig reproducibility")
    parser.add_argument("--preview", type=Path, help="Save a labeled concept sheet at a new path")
    args = parser.parse_args()
    if not (args.write or args.check or args.preview):
        parser.error("Choose --write, --check, or --preview")
    skin, mask = atlases()
    images = (
        (ASSET / "entity/titi.png", skin),
        (ASSET / "entity/titi_eyes.png", mask),
        (ASSET / "gui/chepukha_avatar.png", avatar(skin, mask)),
    )
    if args.write:
        JAVA.write_text(java_geometry(), encoding="utf-8")
        for path, im in images:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(png(im))
    if args.check:
        if JAVA.read_text(encoding="utf-8") != java_geometry():
            raise SystemExit("Generated Java rig drifted")
        for path, im in images:
            with Image.open(path) as old:
                if old.mode != im.mode or old.size != im.size or old.tobytes() != im.tobytes():
                    raise SystemExit(f"Texture drift: {path.name}")
        print(f"PASS: {len(PARTS)} animated joints, {len(UV)} nonoverlapping cubes, three exact texture palettes")
    if args.preview:
        with args.preview.open("xb") as f:
            f.write(png(sheet(skin, mask)))


if __name__ == "__main__":
    main()
