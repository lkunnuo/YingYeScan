"""Check page count, media box, JPEG pixel dimensions and decode every page."""
import pymupdf

for stem, expected in {
    "example": 3, "a4": 3, "longscan": 100, "stress": 200,
    "scancopy-5": 3, "scancopy-6": 3, "scancopy-7": 3,
}.items():
    with pymupdf.open(stem + ".pdf") as document:
        assert len(document) == expected
        for page in document:
            entries = page.get_images()
            assert len(entries) == 1
            image = document.extract_image(entries[0][0])
            actual = image["width"], image["height"]
            assert actual == entries[0][2:4] and min(actual) > 0
            if stem in {"a4", "longscan"}:
                assert sorted(page.rect[2:4]) == [595, 842]
            else:
                ratio = actual[0] / actual[1]
                assert abs(page.rect.width / page.rect.height - ratio) < .003
            raster = page.get_pixmap(matrix=pymupdf.Matrix(.35, .35),
                                     colorspace=pymupdf.csGRAY)
            assert max(raster.samples) - min(raster.samples) > 90
        print(f"{stem} · {expected} pages decoded")
