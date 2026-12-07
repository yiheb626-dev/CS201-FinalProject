# DKU Lost & Found

DKU Lost & Found is a Java Swing desktop application for reporting and finding items around Duke Kunshan University. It was built for CS 201. The campus map is the main interface, so you can start with the place where an item was found and narrow the results by type and date.

## Contents

- [What you can do](#what-you-can-do)
- [Run on Windows](#run-on-windows)
- [Reports and photos](#reports-and-photos)
- [How it works](#how-it-works)
- [Releases](#releases)
- [Credits](#credits)

## What you can do

- **Browse the campus map.** Click any of the 24 marked areas to see its reports. Zoom with the mouse wheel, drag the map when zoomed in, and use **Fit map** to reset the view.
- **Search for an item.** Combine item type, campus area, and an inclusive date range. **Clear** removes the filters and map selection and closes the results panel.
- **Report a found item.** Select **+**, enter an item name and type, choose the pickup time and location, and attach a photo. Click the map or use the location list to set the area. Include a phone number, an email address, or both.
- **Enter Chinese with Windows Pinyin.** The item name and description support the Windows candidate list and display the selected Chinese characters.
- **Inspect a report.** Open a result to see the item details and the finder's contact information. Select **View photo** to open the image in a separate window with zoom controls.
- **Delete a report.** Open a result, select the red **Delete report** button, then confirm **Delete**. This permanently removes the local report and its saved photo. The results and saved report count update after the removal succeeds.

## Run on Windows

### Run the release JAR

Install **Java 17 or later**, [download the latest `DKULostAndFound.jar`](https://github.com/yiheb626-dev/CS201-FinalProject/releases/latest/download/DKULostAndFound.jar), and open PowerShell in the download folder.

```powershell
java -jar .\DKULostAndFound.jar
```

Choose **Search** to find the bundled `la tiao` example. The JAR adds it when it initializes an empty data folder. Its contact address is a placeholder. After you delete reports and empty the folder, the example stays gone on restart. New reports saved from the JAR stay in `%USERPROFILE%\DKU Lost and Found Demo`.

To upgrade, close the running app and replace the old JAR with the new download. The new version reads your existing reports from the same data folder.

### Build from source in PowerShell

Install **JDK 17 or later** and make sure `javac`, `java`, and `jar` are available. The application uses the Java standard library. Run these commands from the repository root.

```powershell
$sources = Get-ChildItem -LiteralPath '.\src' -Filter '*.java' | Select-Object -ExpandProperty FullName
New-Item -ItemType Directory -Path '.\out\classes' -Force | Out-Null
javac --release 17 -encoding UTF-8 -d '.\out\classes' $sources
if ($LASTEXITCODE -ne 0) { throw 'Java compilation failed' }
Copy-Item -LiteralPath '.\src\campus-map.jpg' -Destination '.\out\classes\campus-map.jpg' -Force
java -cp '.\out\classes' Main
```

The campus map is a classpath resource. The copy command places it next to `Main.class`.

To package the executable JAR with the map and demo report, compile first using the commands above, then run the following.

```powershell
jar --create --file '.\out\DKULostAndFound.jar' --main-class Main -C '.\out\classes' . -C . demo
java -jar '.\out\DKULostAndFound.jar'
```

### IntelliJ IDEA

1. Import the repository using **File → New → Project from Existing Sources** and select a Java SDK.
2. If needed, right-click `src` and choose **Mark Directory as → Sources Root**.
3. Open [Main.java](src/Main.java) and run its `main` method.

## Reports and photos

Pickup times use the campus time zone, Asia/Shanghai. Use `YYYY-MM-DD HH:MM` for pickup times and `YYYY-MM-DD` for search dates. The form checks the syntax of email addresses locally. It performs no email delivery or mailbox lookup.

The photo picker accepts JPEG and PNG files and checks the format from the file contents. Inputs larger than 30 MiB are rejected. JPEG imports apply EXIF orientation before preview and storage. Photos with a long edge over 1,400 pixels are scaled down proportionally and saved as JPEG. The source image stays in place. **100%** in the photo viewer refers to the dimensions of the saved image.

The application stores each item and its photo in a `<UUID>.report` file. Running from source uses `%USERPROFILE%\DKU Lost and Found` by default. Reports remain available after restart. To give the release a separate data folder, run `java '-Ddku.data.dir=.\out\demo-data' -jar .\DKULostAndFound.jar`.

## How it works

| Component | Responsibility |
| --- | --- |
| [CampusArea.java](src/CampusArea.java) and [CampusMap.java](src/CampusMap.java) | Define the 24 polygons and transform between image and screen coordinates for drawing and hit detection. |
| [CampusWindowRoot.java](src/CampusWindowRoot.java) | Buffers the main window and native dropdown repaints at the display's pixel scale to prevent stale pixels around forms and menus. |
| [SearchBar.java](src/SearchBar.java) and [ReportIndex.java](src/ReportIndex.java) | Translate form controls into filters and use a type index, an area index, and an ordered date index to find matching reports. |
| [ReportForm.java](src/ReportForm.java) and [FoundItem.java](src/FoundItem.java) | Validate the report fields and capture the report metadata. |
| [ReportStore.java](src/ReportStore.java) | Write and delete versioned report files and load metadata and photos. The search index reflects successful disk changes. |
| [PhotoFiles.java](src/PhotoFiles.java) and [PhotoViewer.java](src/PhotoViewer.java) | Validate formats, correct JPEG orientation, resize photos, and display saved images. |

Each index stores references to the same immutable reports. A query starts from the smallest applicable candidate set, checks every enabled filter, and sorts matches by pickup time, newest first. Photo import, report saves and deletions, and photo loading in the detail view run off the Swing event dispatch thread.

## Releases

- **v1.0.3** adds local report deletion and fixes stale pixels when opening or scrolling Windows dropdowns. [Download and release notes](https://github.com/yiheb626-dev/CS201-FinalProject/releases/tag/v1.0.3)
- **v1.0.2** fixes rotated or mirrored JPEG imports and rejects files whose contents are neither JPEG nor PNG. [Download and release notes](https://github.com/yiheb626-dev/CS201-FinalProject/releases/tag/v1.0.2) · [Photo import changes and tests](https://github.com/yiheb626-dev/CS201-FinalProject/blob/main/VERSION2.md)
- [All releases](https://github.com/yiheb626-dev/CS201-FinalProject/releases)

## Credits

The base image is cropped from the [2023 Duke Kunshan University campus map](https://gsi-static.dukekunshan.edu.cn/wp-content/uploads/2025/01/21144607/DKU-Campus-Map-2023.pdf). The app's clickable regions are listed in [Areas.md](src/Areas.md).

ChatGPT/Codex assisted with parts of the implementation, debugging, testing, and documentation.
