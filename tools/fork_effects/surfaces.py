"""Draws the surfaces of Bump Map 2 and the sample sound of the tutorial from code: no photographs, recordings or other apps' pictures.

Every surface repeats without a seam. Needs numpy, scipy, Pillow and ffmpeg:  python tools/fork_effects/surfaces.py"""
import subprocess
import wave
from pathlib import Path

import numpy as np
from PIL import Image
from scipy.ndimage import gaussian_filter, map_coordinates
from scipy.spatial import cKDTree

ASSETS = Path(__file__).resolve().parents[2] / "shared/assets"
N = 1024


def noise(rng, size, across, down, power=1.0):
    """Noise that repeats: about [across] by [down] blotches, with finer ones that weaken as fast as [power] says."""
    fy, fx = np.fft.fftfreq(size, 1 / size)[:, None], np.fft.fftfreq(size, 1 / size)[None, :]
    far = np.sqrt((fx / across) ** 2 + (fy / down) ** 2)
    spectrum = np.fft.fft2(rng.standard_normal((size, size))) * far / (0.4 + far ** (2 + power))
    spectrum[0, 0] = 0
    made = np.fft.ifft2(spectrum).real
    return made / made.std()


def cells(rng, size, count, bend):
    """The distances to the nearest and the second nearest of [count] points and which one is nearest, on a sheet bent by [bend] pixels."""
    points = rng.random((count, 2)) * size
    around = np.concatenate([points + (dx * size, dy * size) for dx in (-1, 0, 1) for dy in (-1, 0, 1)])
    y, x = np.mgrid[0:size, 0:size].astype(float)
    x += bend * noise(rng, size, 6, 6)
    y += bend * noise(rng, size, 6, 6)
    far, which = cKDTree(around).query(np.stack([x, y], -1), k=2, workers=-1)
    return far[..., 0], far[..., 1], which[..., 0] % count


def shift(picture, dx, dy):
    y, x = np.mgrid[0:picture.shape[0], 0:picture.shape[1]].astype(float)
    return map_coordinates(picture, [y + dy, x + dx], order=1, mode="grid-wrap")


def weave(rng, size, threads, uneven):
    """A plain weave: every thread goes over one and under the next."""
    y, x = np.mgrid[0:size, 0:size] / size * threads
    x = x + uneven * noise(rng, size, 5, 16)
    y = y + uneven * noise(rng, size, 16, 5)
    over = np.where((np.floor(x) + np.floor(y)) % 2 == 0, 1.0, -1.0) * np.abs(np.sin(np.pi * x) * np.sin(np.pi * y)) ** 0.5
    along, across = 1 - np.abs(np.sin(np.pi * (x - 0.5))) ** 3, 1 - np.abs(np.sin(np.pi * (y - 0.5))) ** 3
    warp, weft = along * (1 + 0.45 * over), across * (1 - 0.45 * over)
    fibres = noise(rng, size, 40, 300) * (warp > weft) + noise(rng, size, 300, 40) * (warp <= weft)
    return gaussian_filter(np.maximum(warp, weft) + 0.035 * fibres + 0.05 * noise(rng, size, 6, 6), 0.8, mode="wrap")


def leather(rng):
    first, second, _ = cells(rng, N, 420, 14)
    folds = 1 - np.exp(-(second - first) / 7)
    small, next_one, _ = cells(rng, N, 5200, 4)
    grain = 1 - np.exp(-(next_one - small) / 2.2)
    return gaussian_filter(folds + 0.3 * grain + 0.28 * noise(rng, N, 5, 5), 0.8, mode="wrap")


def earth(rng):
    first, second, which = cells(rng, N, 130, 11)
    crack = np.clip((second - first) / 9, 0, 1)
    dome = np.clip((second - first) / 70, 0, 1) ** 0.6
    level = rng.random(130)[which]
    return gaussian_filter(1.7 * crack + 0.5 * dome + 0.25 * level * crack + 0.13 * noise(rng, N, 60, 60, 0.6) * crack, 0.9, mode="wrap")


def plaster(rng):
    strokes = shift(noise(rng, N, 7, 22), 30 * noise(rng, N, 3, 3), 30 * noise(rng, N, 3, 3))
    return gaussian_filter(np.maximum(strokes, -0.6) + 0.5 * noise(rng, N, 5, 5) + 0.12 * noise(rng, N, 80, 80), 1.0, mode="wrap")


def wood(rng):
    x = np.arange(N)
    edges = np.sort(np.concatenate([[0], np.cumsum(rng.dirichlet(np.full(7, 30.0)))[:-1] * N])).astype(int)
    plank = np.searchsorted(edges, x, side="right") - 1
    gap = np.min(np.abs((x[:, None] - edges[None, :] + N / 2) % N - N / 2), axis=1)
    grain = noise(rng, N, 90, 3) + 0.6 * noise(rng, N, 30, 2)
    turned = np.empty_like(grain)
    for k in range(len(edges)):  # each plank has a grain of its own
        turned[:, plank == k] = np.roll(grain, int(rng.integers(N)), axis=0)[:, plank == k]
    height = 0.42 * turned + 0.35 * rng.standard_normal(len(edges))[plank][None, :]
    return gaussian_filter(height - 4.5 * np.exp(-(gap / 2.6) ** 2)[None, :], 0.7, mode="wrap")


def stucco(rng):
    y, x = np.mgrid[0:N, 0:N]
    half = N // 2
    row = y // half
    gap_y = np.minimum(y % half, half - y % half)
    beside = (x + row * half // 2) % half  # panels laid like bricks
    gap_x = np.minimum(beside, half - beside)
    joint = np.exp(-(np.minimum(gap_x, gap_y) / 3.5) ** 2)
    drops = np.clip(noise(rng, N, 70, 70, 2), -0.4, 1.6)
    return gaussian_filter(drops - 5.5 * joint, 0.9, mode="wrap")


def save(height, name, spread):
    height = (height - height.mean()) / height.std()
    Image.fromarray(np.clip(128 + spread * height, 0, 255).round().astype(np.uint8)).save(ASSETS / "effects" / name, optimize=True)


def slopes(rng):
    """The weave as slopes, for projects that ask for the older look: 1029 pixels wide, kept in two files."""
    cloth = weave(rng, 1029, 70, 0.10)
    planes = []
    for axis, spread in ((1, 22), (0, 29)):
        slope = np.roll(cloth, -1, axis) - np.roll(cloth, 1, axis)
        planes.append(128 + spread * slope / slope.std())
    picture = np.stack([*planes, np.full_like(cloth, 128)], -1)[:N]
    picture = Image.fromarray(np.clip(picture, 0, 255).round().astype(np.uint8))
    picture.crop((0, 0, 515, N)).save(ASSETS / "effects/bumpmap2-weave-a.png", optimize=True)
    picture.crop((515, 0, 1029, N)).save(ASSETS / "effects/bumpmap2-weave-b.png", optimize=True)


def sound():
    """A short plucked tune with a soft kick on every beat, 120 beats a minute."""
    rate, beat = 44100, 0.5
    out = np.zeros(int(rate * 4.34))

    def add(at, samples):
        start = int(at * rate)
        samples = samples[:len(out) - start]
        out[start:start + len(samples)] += samples

    t = np.arange(int(rate * 0.9)) / rate
    for k, step in enumerate([0, 7, 12, 16, 14, 12, 7, 4, 5, 9, 12, 17, 16, 12, 7, 12]):
        pitch = 220 * 2 ** (step / 12)
        add(k * beat / 2, 0.22 * np.exp(-5 * t) * sum(np.sin(2 * np.pi * pitch * h * t) * np.exp(-3 * h * t) / h for h in (1, 2, 3, 4)))
    for k in range(8):
        add(k * beat, 0.5 * np.exp(-14 * t) * np.sin(2 * np.pi * (48 * t - 5 * np.exp(-28 * t))))
    out[-2000:] *= np.linspace(1, 0, 2000)
    out *= 0.8 / np.abs(out).max()
    target = ASSETS / "tutorial/sound.m4a"
    plain = target.with_suffix(".wav")
    with wave.open(str(plain), "wb") as f:
        f.setnchannels(1); f.setsampwidth(2); f.setframerate(rate); f.writeframes((out * 32767).astype("<i2").tobytes())
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", plain, "-c:a", "aac", "-b:a", "48k", "-map_metadata", "-1", target], check=True)
    plain.unlink()


if __name__ == "__main__":
    save(weave(np.random.default_rng(1), N, 72, 0.12), "bumpmap2-canvas.png", 16)
    save(leather(np.random.default_rng(2)), "bumpmap2-leather.png", 24)
    save(earth(np.random.default_rng(3)), "bumpmap2-earth.png", 31)
    save(plaster(np.random.default_rng(4)), "bumpmap2-plaster.png", 23)
    save(wood(np.random.default_rng(5)), "bumpmap2-wood.png", 17)
    save(stucco(np.random.default_rng(6)), "bumpmap2-stucco.png", 9)
    slopes(np.random.default_rng(7))
    sound()
