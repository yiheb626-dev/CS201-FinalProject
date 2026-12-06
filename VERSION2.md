# DKU Lost & Found Version 2 Release Notes

Codex tested the Windows desktop application at commit `5f7d431` on `main` and fixed two photo import bugs.

## Fixes

| Issue | Previous behavior | Version 2 behavior |
| --- | --- | --- |
| Incorrect JPEG orientation | Photos that relied on EXIF orientation could appear sideways, upside down, or mirrored in the preview and saved report. | The importer reads the EXIF orientation and rotates or flips the pixels before previewing and saving the image. If the orientation is missing or invalid, the original pixel orientation is used. |
| Unsupported image formats accepted | The photo picker accepted GIF and BMP files even though the interface listed JPEG and PNG. | The importer identifies the format from the file contents and accepts JPEG and PNG only. A GIF or BMP renamed to `.png` is still rejected. |

## Changed files

- [`src/PhotoFiles.java`](src/PhotoFiles.java) checks the image format and applies JPEG orientation within the existing import and resizing flow.
- [`src/JpegOrientation.java`](src/JpegOrientation.java) reads EXIF orientation and handles all eight orientation values.
- [`tests/PhotoFilesTest.java`](tests/PhotoFilesTest.java) adds regression tests for photo import.
- [`README.md`](README.md) documents how JPEG orientation is handled.

## Verification

- Photo import regression tests passed for all eight EXIF orientations in both byte orders, invalid EXIF metadata, renamed GIF and BMP files, and resizing transparent PNGs onto a white background.
- On Windows, the packaged JAR launched and loaded the bundled example. A new report with a photo was saved and found after restart using location, item type, and date filters. The saved photo displayed in the correct orientation.
- Manual testing of the Windows Pinyin input method was outside the scope of this verification.

## Run Version 2

For a fresh checkout, follow the [build and packaging instructions](README.md#build-from-source-in-powershell). If you have the packaged `DKULostAndFound-version2.jar`, open PowerShell in the folder containing that file and run it with Java 17 or later.

```powershell
java -jar .\DKULostAndFound-version2.jar
```
