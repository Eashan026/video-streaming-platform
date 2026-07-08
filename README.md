# StreamHub — Video Streaming Platform

A full working video streaming web app built for an internship project.
INTERN ID CITS4628

## Tech stack (and why)

| Layer | Language | What it does |
|---|---|---|
| Interface | **HTML** + CSS | Structure and styling of 3 pages: home (video grid), watch (player), upload (form) |
| Client logic | **JavaScript** | Talks to the backend using `fetch()`, renders video cards, handles search, builds and sends the upload form, controls the `<video>` player |
| Server / backend | **Java** | A standalone HTTP server (no frameworks) that serves the frontend files, stores video metadata, accepts uploads, and streams video bytes to the browser |

> Note on "C": C isn't practical for serving HTTP or handling a browser
> upload without pulling in a big networking library, so the backend logic
> was implemented in Java instead, using only the JDK's built-in
> `com.sun.net.httpserver` package — no external frameworks or libraries
> at all (no Spring, no Maven, nothing to install). If your viva panel
> specifically asks "why not C," this is the answer: Java's built-in
> HTTP server class made it possible to do everything (routing, file I/O,
> byte-range streaming, multipart parsing) with just the JDK, which C
> doesn't provide out of the box.

## Project structure

```
streamhub/
├── frontend/
│   ├── index.html      -> home page, video grid + search
│   ├── watch.html       -> video player page
│   ├── upload.html      -> upload form
│   ├── style.css        -> all styling (dark theme)
│   └── app.js            -> all client-side JavaScript
└── backend/
    ├── VideoStreamServer.java  -> the entire Java backend, single file
    └── videos/                 -> uploaded / sample .mp4 files live here
```

## How to run it

You need a JDK installed (Java 11+). Then:

```bash
cd backend
javac VideoStreamServer.java
java VideoStreamServer
```

Open **http://localhost:8080** in your browser.

Drop a couple of `.mp4` files into `backend/videos/` (see the note in that
folder), or just use the Upload page directly.

## How the pieces fit together (for your viva)

**1. Frontend (HTML/JS) talks to backend (Java) over plain HTTP.**
There's no framework in between — `app.js` calls `fetch('/api/videos')`,
`fetch('/api/upload', {method:'POST', body: formData})`, and sets
`<video>.src = '/stream/filename.mp4'`. That's the entire contract between
frontend and backend.

**2. `VideoStreamServer.java` uses `com.sun.net.httpserver.HttpServer`**
(built into every JDK) instead of a framework like Spring. It registers
4 routes ("contexts"), each with its own handler class:
- `/` → serves static files (index.html, style.css, app.js)
- `/api/videos` → returns video metadata as JSON
- `/api/upload` → receives a new video + saves it
- `/stream/<file>` → sends video bytes to the browser

**3. Video metadata is stored in memory** (a `List<Map<String,String>>`),
not a database. This keeps the project dependency-free and easy to
explain — every video's title, description, filename, and upload time
sits in one Java list on the server, and a hand-written method turns
that list into a JSON string for the frontend (no JSON library used).

**4. File upload is parsed manually.** Browsers send file uploads as
`multipart/form-data`. Rather than using a library, `UploadHandler`
reads the raw request bytes and splits them on the multipart boundary
itself, separating the `title`/`description` text fields from the raw
video bytes, then writes the video to `backend/videos/`. This is the
part most worth walking through in a viva — it shows you understand
what "multipart form data" actually looks like on the wire, not just
how to call a library that handles it for you.

**5. The actual "streaming" mechanic is HTTP Range requests.**
When you press play, the browser doesn't download the whole video file
first — it requests small byte ranges as needed (e.g. `Range: bytes=0-`,
then jumps to `Range: bytes=4500000-` if you scrub the progress bar).
`StreamHandler` reads that `Range` header, seeks directly to that byte
offset in the file with `RandomAccessFile`, and replies with HTTP status
**206 Partial Content** plus a `Content-Range` header — instead of 200 OK
with the full file. This is the actual, real-world mechanism every video
site (YouTube, Netflix, etc.) uses under the hood, just without adaptive
bitrate / CDN layers on top.

## Possible follow-up questions to be ready for

- **"Why not a database?"** — Kept it in-memory (`List<Map>`) for
  simplicity and because the JDK has no built-in database; this could be
  swapped for SQLite/MySQL without changing the frontend at all, since
  the JSON contract at `/api/videos` would stay the same.
- **"What happens if you restart the server?"** — In-memory data resets
  to the two seed entries; uploaded video *files* stay on disk in
  `videos/` but their metadata entries are lost. Worth mentioning as a
  known limitation/next step (persist to a JSON file or real DB).
- **"Is this production-ready?"** — No; there's no authentication, no
  HTTPS, no adaptive bitrate, no CDN. It demonstrates the core streaming
  mechanic (range requests) and full-stack request flow, which is the
  point of the exercise.
