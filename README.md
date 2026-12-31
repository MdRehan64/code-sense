# CodeSense

An AI-assisted online code evaluator. Write Java, C, C++ or Python in the browser, run it with a live console, and get an AI debugging hint when it fails.

## Features

- **Four languages:** Java, C, C++ and Python.
- **Live console:** type input while the program is running.
- **AI Diagnostic:** on a compile error, runtime error or timeout, Gemini explains the cause and suggests a direction. It does not rewrite your code.
- **Accounts:** sign up and log in (Google sign-in is optional). Each user sees only their own history.
- **History:** past runs with source code and output.
- **Code Journey:** a monthly table of what you ran each day and your programming time.
- **Analytics:** success rate, status distribution and AI usage.
- **Learn menu:** links to tutorials for each language.
- **Responsive design** for phones, tablets and desktops, with light and dark themes.

## Architecture

| Part | Technology | Hosted on |
|---|---|---|
| Frontend | HTML, CSS, JavaScript (`docs/`) | GitHub Pages |
| Backend | Java 21, JDK HttpServer (`src/`) | Render, using the `Dockerfile` |
| Database | PostgreSQL, or SQLite for local use | Neon |
| AI hints | Google Gemini API | |

## Run locally

You need JDK 21 or newer. To run C, C++ or Python programs you also need `gcc`, `g++` and Python on your PATH.

Windows (PowerShell):

    mkdir out
    javac -encoding UTF-8 -cp lib/sqlite-jdbc-3.53.4.0.jar -d out (Get-ChildItem -Recurse src -Filter *.java).FullName
    java -cp "out;lib/sqlite-jdbc-3.53.4.0.jar" com.sce.Main

Linux / macOS:

    mkdir -p out
    javac -encoding UTF-8 -cp lib/sqlite-jdbc-3.53.4.0.jar -d out $(find src -name "*.java")
    java -cp out:lib/sqlite-jdbc-3.53.4.0.jar com.sce.Main

The API starts at `http://localhost:8080/api`. Then serve the frontend:

    python -m http.server 5500 -d docs

and open `http://localhost:5500`.

If you use VS Code Live Server, set `DB_PATH` to a file outside the project folder. Otherwise the page reloads every time the database changes.

A local server runs without the sandbox. Do not expose it to the internet.

## Deploy

### 1. Database (Neon)

Create a project and copy its connection string (`postgresql://...`).

### 2. Backend (Render)

1. New **Web Service**, connect the repository, choose **Docker** as the language.
2. Add the environment variables `SCE_AI_API_KEY` and `DATABASE_URL`.
3. Deploy. The logs should show `Database: Postgres`.

### 3. Frontend (GitHub Pages)

1. In `docs/js/app.js`, set `API_BASE` to your Render URL followed by `/api`.
2. In the repository, open **Settings > Pages**, choose **Deploy from a branch**, branch `main`, folder `/docs`.

## Environment variables

| Name | Purpose |
|---|---|
| `SCE_AI_API_KEY` | Gemini API key. Set it only in the hosting settings, never in the code. |
| `DATABASE_URL` | PostgreSQL connection string. If empty, a SQLite file is used. |
| `GOOGLE_CLIENT_ID` | Enables Google sign-in. If empty, the button is hidden. |
| `DB_PATH` | Location of the SQLite file. |
| `SANDBOX` | `1` runs submitted code as an unprivileged user (Linux, server running as root). Already set in the Dockerfile. |
| `EXEC_TIMEOUT_MS` | CPU time limit per program. Default `10000`. |

## Google sign-in (optional)

1. In Google Cloud Console, create an OAuth client ID of type **Web application**.
2. Add your site's origin (for example `https://USERNAME.github.io`) and `http://localhost:5500` to **Authorized JavaScript origins**.
3. Set the client ID as `GOOGLE_CLIENT_ID`.

## Limitations

- The sandbox does **not** block network access for submitted code.
- Only standard libraries. No third-party packages, multiple files or GUI programs.
- At most 4 programs run at the same time, and a program is stopped after 2 minutes.
- On Render's free plan the server sleeps when idle, so the first request can be slow.
