#!/usr/bin/env -S uv run
# /// script
# requires-python = ">=3.11"
# dependencies = ["pillow"]
# ///
"""Builds the launcher icon and TV banner foregrounds from the layers that design/icon/bookworms.py renders."""

from pathlib import Path

from PIL import Image, ImageChops, ImageCms, ImageDraw

ROOT = Path(__file__).resolve().parents[1]
LAYERS = ROOT / "design/icon/layers"
OUTPUT = ROOT / "app/src/main/res/drawable-nodpi"
SRGB = ImageCms.ImageCmsProfile(ImageCms.createProfile("sRGB")).tobytes()
# Each adaptive layer at xxxhdpi: 108 × 108 dp for the icon, and 1.5 times the 160 × 90 dp banner.
SIZES = {"launcher": (432, 432), "banner": (960, 540)}


def check_safe_zone(layer):
    """Stops if any part of the launcher layer falls outside the 66 dp circle that every mask keeps."""
    outside = Image.new("L", layer.size, 255)
    radius = layer.width * 33 / 108
    center = layer.width / 2
    ImageDraw.Draw(outside).ellipse(
        [center - radius, center - radius, center + radius, center + radius], fill=0)
    if ImageChops.multiply(layer.getchannel("A"), outside).getbbox():
        raise ValueError("launcher.png reaches outside the adaptive icon's 66 dp safe zone")


def main():
    for name, size in SIZES.items():
        layer = Image.open(LAYERS / f"{name}.png").convert("RGBA")
        if name == "launcher":
            check_safe_zone(layer)
        path = OUTPUT / f"{name}_foreground.png"
        layer.resize(size, Image.LANCZOS).save(path, icc_profile=SRGB, optimize=True)
        print(f"{path.relative_to(ROOT)}: {size[0]} × {size[1]}")


if __name__ == "__main__":
    main()
