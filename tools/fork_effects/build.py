#!/usr/bin/env python3
"""Write this fork's own effects into the effect pack: their definitions, their place in the list and their RU/UK names."""
import json
import re
from pathlib import Path

import shaders as S

PACK = Path(__file__).resolve().parents[2] / "shared/assets/effects"
SINCE = "5.8.0"


def f(id, label, ru, uk, default, lo, hi, step=0.01, **more):
    return {"id": id, "label": label, "type": "float", "default": default, "min": lo, "max": hi, "step": step, **more}, ru, uk


def color(id, label, ru, uk, default, **more):
    return {"id": id, "label": label, "type": "color", "default": default, **more}, ru, uk


def choice(id, label, ru, uk, default, options, **more):
    """options: (English, Russian, Ukrainian)"""
    return {"id": id, "label": label, "type": "choice", "default": default, "options": [o[0] for o in options], **more}, ru, uk, options


def switch(id, label, ru, uk, default, **more):
    return {"id": id, "label": label, "type": "switch", "default": default, **more}, ru, uk


def beat(when=None, decay=0.4):
    more = {"when": when} if when else {}
    return [
        f("decay", "Decay", "Затухание", "Згасання", decay, 0.05, 2, unit="s", **more),
        choice("beats", "Beats", "Биты", "Біти", 0, [("Every Beat", "Каждый бит", "Кожен біт"), ("Every 2nd Beat", "Каждый 2-й бит", "Кожен 2-й біт"),
                                                    ("Every 4th Beat", "Каждый 4-й бит", "Кожен 4-й біт")], **more),
        f("offset", "Offset", "Сдвиг", "Зсув", 0, -1, 1, unit="s", **more),
        f("bpm", "BPM", "BPM", "BPM", 120, 20, 300, 1, **more),
    ]


SHAPE_FROM = choice("source", "Outline Of", "Контур", "Контур", 0, [("Auto", "Авто", "Авто"), ("Cut-out Edge", "Край выреза", "Край вирізу"),
                                                                   ("Bright Parts", "Яркие места", "Яскраві місця")])
FLARE = lambda d: f("flare", "Beat Flare", "Вспышка на бит", "Спалах на біт", d, 0, 2, percent=True)
MARKS = " Uses the marks made with Mark Beats on the music clip; without them it follows the BPM setting."
MARKS_RU = " Биты берутся из меток «Отметить биты» на клипе с музыкой, без меток эффект идёт по настройке BPM."
MARKS_UK = " Біти беруться з міток «Позначити біти» на кліпі з музикою, без міток ефект іде за налаштуванням BPM."

KINDS = [  # English, Russian, Ukrainian; the last two need the blurred copies
    ("Zoom Punch", "Зум-удар", "Зум-удар"), ("Shake", "Тряска", "Тряска"), ("Flash", "Вспышка", "Спалах"), ("Darken", "Затемнение", "Затемнення"),
    ("RGB Hit", "RGB-удар", "RGB-удар"), ("Glitch Hit", "Глитч-удар", "Гліч-удар"), ("Rush", "Рывок", "Ривок"), ("Swing", "Качели", "Гойдалка"),
    ("Wave", "Волна", "Хвиля"), ("Double Zoom", "Двойной зум", "Подвійний зум"), ("Combo Hit", "Комбо-удар", "Комбо-удар"),
    ("Flash & Zoom", "Вспышка с зумом", "Спалах із зумом"), ("Light Leak Hit", "Удар засветкой", "Удар засвіткою"), ("Burn Flash", "Прожог", "Пропал"),
    ("VHS Break", "VHS-срыв", "VHS-зрив"), ("Film Look", "Кинокадр", "Кінокадр"), ("Glow Hit", "Свечение", "Світіння"), ("Explosion", "Взрыв", "Вибух"),
]

SIGNED = lambda id, en, ru, uk, **more: f(id, en, ru, uk, 0, -1, 1, percent=True, **more)
HUES = [("red", "Red", "Красный", "Червоний"), ("orange", "Orange", "Оранжевый", "Помаранчевий"), ("yellow", "Yellow", "Жёлтый", "Жовтий"), ("green", "Green", "Зелёный", "Зелений"),
        ("cyan", "Cyan", "Голубой", "Блакитний"), ("blue", "Blue", "Синий", "Синій"), ("violet", "Violet", "Фиолетовый", "Фіолетовий"), ("magenta", "Magenta", "Пурпурный", "Пурпуровий")]
CURVES = [("all", "All", "Все", "Усі"), ("red", "Red", "Красный", "Червоний"), ("green", "Green", "Зелёный", "Зелений"), ("blue", "Blue", "Синий", "Синій")]
GRADE = [
    choice("page", "Section", "Раздел", "Розділ", 0, [("Basic", "Основное", "Основне"), ("Curves", "Кривые", "Криві"), ("HSL", "HSL", "HSL")]),
    *[(dict(p[0], when={"page": [0]}), *p[1:]) for p in [
        f("exposure", "Exposure", "Экспозиция", "Експозиція", 0, -2, 2, unit="EV"),
        SIGNED("brightness", "Brightness", "Яркость", "Яскравість"),
        SIGNED("contrast", "Contrast", "Контраст", "Контраст"),
        SIGNED("highlights", "Highlights", "Светлые участки", "Світлі ділянки"),
        SIGNED("shadows", "Shadows", "Тени", "Тіні"),
        SIGNED("temperature", "Temperature", "Температура", "Температура"),
        SIGNED("tint", "Tint", "Тинт", "Тинт"),
        SIGNED("saturation", "Saturation", "Насыщенность", "Насиченість"),
        SIGNED("vibrance", "Vibrance", "Сочность", "Соковитість"),
        f("hue", "Hue", "Оттенок", "Відтінок", 0, -180, 180, 1, unit="°"),
    ]],
    choice("channel", "Channel", "Канал", "Канал", 0, [c[1:] for c in CURVES], when={"page": [1]}),
    *[f(c[0] + id, en, ru, uk, at, 0, 1, percent=True, when={"page": [1], "channel": [i]}) for i, c in enumerate(CURVES)
      for id, en, ru, uk, at in (("Dark", "Dark (25%)", "Тёмные (25%)", "Темні (25%)", 0.25), ("Mid", "Middle (50%)", "Середина (50%)", "Середина (50%)", 0.5),
                                 ("Bright", "Bright (75%)", "Светлые (75%)", "Світлі (75%)", 0.75))],
    choice("range", "Color", "Цвет", "Колір", 0, [h[1:] for h in HUES], when={"page": [2]}),
    *[SIGNED(h[0] + id, en, ru, uk, when={"page": [2], "range": [i]}) for i, h in enumerate(HUES)
      for id, en, ru, uk in (("Hue", "Hue", "Оттенок", "Відтінок"), ("Sat", "Saturation", "Насыщенность", "Насиченість"), ("Light", "Lightness", "Яркость", "Яскравість"))],
]

EFFECTS = [
    dict(id="schizomax", name="Schizomax", ru="Шизомакс", uk="Шизомакс", category="distort", after="glitch",
         description="One dial from 0 to 100: the further it goes, the wilder the shake, zoom, color split, glitch, fisheye, acid colors and inversion get." + MARKS,
         dru="Одна шкала от 0 до 100: чем больше, тем лютее тряска, зум, RGB, глитч, рыбий глаз, кислотные цвета и инверсия." + MARKS_RU,
         duk="Одна шкала від 0 до 100: що більше, то лютіші тряска, зум, RGB, гліч, риб'яче око, кислотні кольори та інверсія." + MARKS_UK,
         params=[
             f("chaos", "Chaos", "Шизомакс", "Шизомакс", 60, 0, 100, 1),
             choice("sync", "Hits", "Удары", "Удари", 1, [("By Speed", "По скорости", "За швидкістю"), ("On Beat", "На бит", "На біт")]),
             f("frequency", "Chaos Speed", "Скорость хаоса", "Швидкість хаосу", 6, 0, 30, 0.1),
             choice("colors", "Colors", "Цвета", "Кольори", 0, [("Acid", "Кислотные", "Кислотні"), ("Red", "Красные", "Червоні"),
                                                               ("Black & White", "Чёрно-белые", "Чорно-білі")]),
             f("flash", "White Flash", "Белая вспышка", "Білий спалах", 1, 0, 1, percent=True),
             f("seed", "Variant", "Вариант", "Варіант", 0, 0, 99, 1),
             *beat({"sync": [1]}, 0.35)],
         sksl=S.SCHIZO, moving=True),
    dict(id="breakcore", name="Breakcore", ru="Брейккор", uk="Брейккор", category="distort", after="schizomax",
         description="Big pixels, sliding color blocks, pixel sorting in strips and acid colors, with a flash on the beat." + MARKS,
         dru="Крупные пиксели и цветные блоки, сортировка пикселей полосами, кислотные цвета, вспышки на бит." + MARKS_RU,
         duk="Великі пікселі та кольорові блоки, сортування пікселів смугами, кислотні кольори, спалахи на біт." + MARKS_UK,
         params=[
             f("strength", "Strength", "Сила", "Сила", 0.8, 0, 1, percent=True),
             f("pixels", "Pixel Size", "Размер пикселей", "Розмір пікселів", 0.45, 0, 1, percent=True),
             f("sorting", "Pixel Sorting", "Сортировка полосами", "Сортування смугами", 0.6, 0, 1, percent=True),
             f("acid", "Acid Colors", "Кислотные цвета", "Кислотні кольори", 0.7, 0, 1, percent=True),
             f("frequency", "Speed", "Скорость", "Швидкість", 6, 0, 30, 0.1),
             choice("sync", "Beat", "Бит", "Біт", 1, [("Off", "Без бита", "Без біта"), ("Flash On Beat", "Вспышки на бит", "Спалахи на біт"),
                                                     ("Only On Beat", "Только на бит", "Лише на біт")]),
             f("flash", "Flash", "Вспышка", "Спалах", 0.85, 0, 1, percent=True, when={"sync": [1, 2]}),
             *beat({"sync": [1, 2]}, 0.25)],
         sksl=S.BREAKCORE, moving=True),
    dict(id="strobe", name="Strobe", ru="Стробоскоп", uk="Стробоскоп", category="color", after="beatflash",
         description="Blinks the layer to white, black or any color, steadily or once on every beat." + MARKS,
         dru="Кадр мигает белым, чёрным или любым цветом: постоянно или один раз на каждый бит." + MARKS_RU,
         duk="Кадр блимає білим, чорним або будь-яким кольором: постійно або один раз на кожен біт." + MARKS_UK,
         params=[
             f("strength", "Strength", "Сила", "Сила", 1, 0, 1, percent=True),
             f("frequency", "Frequency", "Частота", "Частота", 8, 0, 30, 0.1, unit="Hz"),
             f("length_", "Flash Length", "Длина вспышки", "Довжина спалаху", 0.5, 0.05, 0.95, percent=True),
             f("softness", "Softness", "Мягкость", "М'якість", 0, 0, 1, percent=True),
             color("color", "Color", "Цвет", "Колір", "#ffffff"),
             switch("alternate", "Two Colors", "Два цвета", "Два кольори", False),
             color("color2", "Second Color", "Второй цвет", "Другий колір", "#000000", when={"alternate": [1]}),
             choice("sync", "Rhythm", "Ритм", "Ритм", 0, [("Steady", "Постоянно", "Постійно"), ("On Beat", "На бит", "На біт")]),
             *beat({"sync": [1]})],
         sksl=S.STROBE, moving=True),
    dict(id="fireaura", name="Fire Aura", ru="Огонь", uk="Вогонь", category="drawing", after="edgeglow",
         description="Flames rise from the outline of the layer and burn behind it. Remove the background first to set a person on fire." + MARKS,
         dru="Пламя поднимается от контура слоя и горит за ним. Чтобы загорелся человек, сначала убери фон." + MARKS_RU,
         duk="Полум'я здіймається від контуру шару й горить за ним. Щоб загорілася людина, спершу прибери тло." + MARKS_UK,
         params=[
             f("strength", "Strength", "Сила", "Сила", 1.1, 0, 2, percent=True),
             f("height", "Flame Height", "Высота пламени", "Висота полум'я", 1, 0.1, 2),
             f("frequency", "Speed", "Скорость", "Швидкість", 1, 0, 4),
             color("color", "Color", "Цвет", "Колір", "#ff7a14"),
             f("light", "Light On Layer", "Свет на слое", "Світло на шарі", 0.5, 0, 1, percent=True),
             SHAPE_FROM, FLARE(0.6), *beat()],
         passes=[("shape", S.SHAPE, 4), ("soft", S.soften("soft", "shape", 0.012), 8), ("broad", S.soften("broad", "soft", 0.05), 8),
                 ("rise", S.FIRE_RISE, 4), ("flame", S.FIRE_FLAME, 4)],
         sksl=S.FIRE, moving=True),
    dict(id="neonaura", name="Neon Aura", ru="Неон", uk="Неон", category="drawing", after="fireaura",
         description="A bright line hugs the outline of the layer, with a soft glow and an electric shimmer. Remove the background first to outline a person." + MARKS,
         dru="Светящаяся линия плотно по контуру слоя, мягкое свечение и мерцание. Чтобы обвести человека, сначала убери фон." + MARKS_RU,
         duk="Яскрава лінія щільно за контуром шару, м'яке світіння та мерехтіння. Щоб обвести людину, спершу прибери тло." + MARKS_UK,
         params=[
             f("width", "Width", "Толщина", "Товщина", 8, 0, 60, 0.1, unit="px"),
             f("glow", "Glow", "Свечение", "Світіння", 1, 0, 2, percent=True),
             f("brightness", "Brightness", "Яркость", "Яскравість", 1.2, 0, 2, percent=True),
             f("flicker", "Flicker", "Мерцание", "Мерехтіння", 0.25, 0, 1, percent=True),
             color("color", "Color", "Цвет", "Колір", "#59bfff"),
             SHAPE_FROM, FLARE(0.6), *beat()],
         passes=[("shape", S.SHAPE, 4), ("soft", S.soften("soft", "shape", 0.02), 8), ("broad", S.soften("broad", "soft", 0.06), 8)],
         sksl=S.NEON, moving=True),
    dict(id="liveoutline", name="Live Outline", ru="Живая обводка", uk="Жива обводка", category="drawing", after="outline",
         description="A moving outline around the layer in seven styles: solid, rainbow, neon, fire, double, running dashes and glitch." + MARKS,
         dru="Подвижная обводка вокруг слоя в семи стилях: цвет, RGB, неон, огонь, двойная, бегущая и глитч." + MARKS_RU,
         duk="Рухома обводка навколо шару в семи стилях: колір, RGB, неон, вогонь, подвійна, біжуча та гліч." + MARKS_UK,
         params=[
             choice("style", "Style", "Стиль", "Стиль", 1, [("Solid", "Цвет", "Колір"), ("Rainbow", "RGB", "RGB"), ("Neon", "Неон", "Неон"), ("Fire", "Огонь", "Вогонь"),
                                                           ("Double", "Двойная", "Подвійна"), ("Dashes", "Бегущая", "Біжуча"), ("Glitch", "Глитч", "Гліч")]),
             f("width", "Width", "Толщина", "Товщина", 14, 0, 100, 0.1, unit="px"),
             f("glow", "Glow", "Свечение", "Світіння", 0.4, 0, 2, percent=True),
             f("frequency", "Speed", "Скорость", "Швидкість", 1, 0, 5),
             color("color", "Color", "Цвет", "Колір", "#ffffff", when={"style": [0, 2, 3, 4, 5, 6]}),
             color("color2", "Second Color", "Второй цвет", "Другий колір", "#000000", when={"style": [4, 5]}),
             f("opacity", "Opacity", "Непрозрачность", "Непрозорість", 1, 0, 1, percent=True),
             SHAPE_FROM, FLARE(0.0), *beat()],
         passes=[("shape", S.SHAPE, 2), ("soft", S.soften("soft", "shape", 0.02), 8), ("broad", S.soften("broad", "soft", 0.05), 8),
                 ("ring", S.RING.replace("DOWN", "0.5"), 2)],
         sksl=S.OUTLINE, moving=True),
    dict(id="blobtrack", name="Blob Tracking", ru="Трекинг", uk="Трекінг", category="drawing", after="liveoutline",
         description="Finds the bright, dark or detailed spots of the picture and marks each one with a frame, its live X and Y and lines between them." + MARKS,
         dru="Находит яркие, тёмные или детальные места кадра и ставит на каждое рамку с живыми координатами X и Y и линиями между ними." + MARKS_RU,
         duk="Знаходить яскраві, темні або детальні місця кадру й ставить на кожне рамку з живими координатами X і Y та лініями між ними." + MARKS_UK,
         params=[
             choice("find", "Find", "Искать", "Шукати", 0, [("Bright", "Яркое", "Яскраве"), ("Dark", "Тёмное", "Темне"), ("Detail", "Детали", "Деталі")]),
             f("density", "Density", "Количество", "Кількість", 4, 1, 10, 1),
             f("sensitivity", "Sensitivity", "Чувствительность", "Чутливість", 0.6, 0, 1, percent=True),
             choice("mark", "Mark", "Метка", "Мітка", 0, [("Box", "Рамка", "Рамка"), ("Corners", "Уголки", "Кутики"), ("Crosshair", "Прицел", "Приціл"), ("Circle", "Круг", "Коло")]),
             f("scale", "Mark Size", "Размер метки", "Розмір мітки", 1, 0.1, 3),
             f("width", "Line Width", "Толщина", "Товщина", 3, 0.5, 20, 0.1, unit="px"),
             choice("lines", "Lines", "Линии", "Лінії", 1, [("None", "Нет", "Немає"), ("Neighbors", "К соседу", "До сусіда"), ("Web", "Сеть", "Мережа")]),
             switch("text", "Coordinates", "Координаты", "Координати", True),
             f("textSize", "Text Size", "Размер текста", "Розмір тексту", 22, 6, 120, 1, unit="px", when={"text": [1]}),
             color("color", "Color", "Цвет", "Колір", "#ffffff"),
             f("opacity", "Opacity", "Непрозрачность", "Непрозорість", 1, 0, 1, percent=True),
             switch("only", "Only The Marks", "Только метки", "Лише мітки", False),
             choice("sync", "Appear", "Появление", "Поява", 0, [("Always", "Всегда", "Завжди"), ("On Beat", "На бит", "На біт")]),
             *beat({"sync": [1]})],
         passes=[("small", S.TRACK_SMALL, 8), ("peak", S.TRACK_PEAK, 8), ("spot", S.TRACK_SPOT, 8), ("near", S.TRACK_NEAR, 8)],
         sksl=S.TRACK, moving=True),
    dict(id="fabric", name="Fabric", ru="Ткань", uk="Тканина", category="procedural", after="filmgrain",
         description="Makes the layer look woven: fine slanted threads show in dark and textured parts, with small specks of color, while bright flat parts stay clean. No light is added, and the colors stay as they are.",
         dru="Слой выглядит сотканным: тонкие косые нити видны в тёмных и пёстрых местах, с мелкими цветными крапинками, а светлые ровные места остаются чистыми. Света не добавляет, цвета не меняет.",
         duk="Шар виглядає витканим: тонкі похилі нитки видно в темних і строкатих місцях, з дрібними кольоровими цятками, а світлі рівні місця лишаються чистими. Світла не додає, кольорів не змінює.",
         params=[
             f("strength", "Strength", "Сила", "Сила", 1, 0, 3, percent=True),
             f("threads", "Threads", "Количество нитей", "Кількість ниток", 127, 20, 400, 1),
             ({"id": "angle", "label": "Angle", "type": "angle", "default": 17, "min": 0, "max": 3600, "step": 0.5}, "Угол", "Кут"),
             f("color", "Color Specks", "Цветные крапинки", "Кольорові цятки", 0.5, 0, 2, percent=True),
             f("lights", "Bright Parts", "Светлые места", "Світлі місця", 0.25, 0, 1, percent=True),
             f("crisp", "Sharpness", "Резкость", "Різкість", 0.6, 0, 2, percent=True),
             f("speed", "Changes Per Second", "Смен в секунду", "Змін за секунду", 0, 0, 30, 1),
             f("seed", "Seed", "Случайность", "Випадковість", 0, 0, 1000, 1)],
         sksl=S.FABRIC),
    dict(id="hitpresets", name="Hit Presets", ru="Готовые пресеты", uk="Готові пресети", category="move", after="schizomax", also=["color", "distort"],
         aliases=["preset", "edit presets", "beat presets"],
         description="Ready looks for edits that hit on every beat: zoom, shake, flash, RGB, glitch, glow and whole sets such as Combo Hit and Explosion. One Strength setting drives everything in the set." + MARKS,
         dru="Готовые наборы для эдитов, которые бьют на каждый бит: зум, тряска, вспышка, RGB, глитч, свечение и целые комбо вроде «Комбо-удар» и «Взрыв». Одна «Сила» управляет всем набором сразу." + MARKS_RU,
         duk="Готові набори для едітів, що б'ють на кожен біт: зум, тряска, спалах, RGB, гліч, світіння та цілі комбо на кшталт «Комбо-удар» і «Вибух». Одна «Сила» керує всім набором одразу." + MARKS_UK,
         params=[
             choice("kind", "Preset", "Пресет", "Пресет", 10, KINDS),
             f("strength", "Strength", "Сила", "Сила", 1, 0, 3, percent=True),
             *beat()],
         presets=KINDS,
         passes=[("lit", S.HITS_BRIGHT, 4, "kind", 15.5), ("soft", S.bloom("lit", 0.015), 4, "kind", 15.5), ("broad", S.bloom("soft", 0.06), 8, "kind", 15.5)],
         sksl=S.HITS),
    dict(id="grade", name="Color Correction", ru="Цветокоррекция", uk="Корекція кольору", category="color", after="coloradjust",
         description="Every color setting in one place: exposure, brightness, contrast, highlights, shadows, temperature, tint, saturation, vibrance and hue, a curve for each channel, and each color on its own. The Color Correction button puts it on one element or on the whole edit.",
         dru="Все настройки цвета в одном месте: экспозиция, яркость, контраст, светлые участки, тени, температура, тинт, насыщенность, сочность и оттенок, кривая для каждого канала и каждый цвет отдельно. Кнопка «Цветокоррекция» ставит его на один элемент или на весь эдит.",
         duk="Усі налаштування кольору в одному місці: експозиція, яскравість, контраст, світлі ділянки, тіні, температура, тинт, насиченість, соковитість і відтінок, крива для кожного каналу та кожен колір окремо. Кнопка «Корекція кольору» ставить його на один елемент або на весь едіт.",
         params=GRADE,
         sksl=S.GRADE),
]

INPUTS = ["time", "cycles", "beat", "beatTime", "beatIndex", "drawn"]
KIND = {"float": "uniform float {};", "angle": "uniform float {};", "choice": "uniform float {};", "switch": "uniform float {};", "color": "layout(color) uniform half4 {};"}


def mentions(text, name):
    return re.search(rf"\b{name}\b", text) is not None


def declare(body, params, targets, whole):
    """The uniforms a shader needs; the last shader names every setting."""
    lines = ["uniform shader image;"] if whole or mentions(body, "image") else []
    lines += ["uniform float2 size;"]
    if whole:
        lines += ["uniform float time;"]
    lines += [f"uniform float {n};" for n in INPUTS if mentions(body, n) and not (whole and n == "time")]
    lines += [f"uniform shader {t};" for t in targets if mentions(body, t)]
    lines += [KIND[p["type"]].format(p["id"]) for p in params if whole or mentions(body, p["id"])]
    return "\n".join(lines) + "\n" + body


def definition(e):
    params = [p[0] for p in e["params"]]
    targets, passes = [], []
    for target, body, down, *only in e.get("passes", []):
        passes.append({"target": target, "sksl": declare(body, params, targets, False), "downsample": down} | ({"when": {"param": only[0], "above": only[1]}} if only else {}))
        targets.append(target)
    out = {"id": e["id"], "name": e["name"], "category": e["category"], "since": SINCE, "description": e["description"], "params": params}
    out |= {k: e[k] for k in ("also", "aliases") if k in e}
    if "presets" in e:
        out["presets"] = [{"name": n[0], "params": {"kind": i}} for i, n in enumerate(e["presets"])]
    if passes:
        out["passes"] = passes
    out["sksl"] = declare(e["sksl"], params, targets, True)
    return out


def slug(name):
    return re.sub("[^a-z0-9]+", "-", name.lower()).strip("-")


def words(e, lang):
    at = {"ru": 1, "uk": 2}[lang]
    params = {}
    for p in e["params"]:
        params[p[0]["id"]] = {"label": p[at]} | ({"options": [o[at] for o in p[3]]} if len(p) > 3 else {})
    named = {"presets": {slug(n[0]): n[at] for n in e["presets"]}} if "presets" in e else {}
    return {"description": e["d" + lang], "name": e[lang], "params": params} | named


def main():
    listed = json.loads((PACK / "index.json").read_text())
    for e in EFFECTS:
        (PACK / f"{e['id']}.json").write_text(json.dumps(definition(e), indent=1, ensure_ascii=False) + "\n")
        if e["id"] not in listed:
            listed.insert(listed.index(e["after"]) + 1, e["id"])
    (PACK / "index.json").write_text(json.dumps(listed, indent=1) + "\n")
    for lang in ("ru", "uk"):
        path = PACK / f"i18n/{lang}.json"
        text = path.read_text()
        table = json.loads(text)
        for e in EFFECTS:
            table["effects"][e["id"]] = words(e, lang)
        table["effects"] = dict(sorted(table["effects"].items()))
        path.write_text(json.dumps(table, ensure_ascii=False, separators=(",", ":")) if "\n" not in text.strip() else json.dumps(table, ensure_ascii=False, indent=1) + "\n")
    print(len(EFFECTS), "effects")


if __name__ == "__main__":
    main()
