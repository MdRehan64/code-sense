# CodeSense

## Chalane ka tarika (apne computer par, JDK 21)

Windows (PowerShell):

    mkdir out
    javac -encoding UTF-8 -cp lib/sqlite-jdbc-3.53.4.0.jar -d out (Get-ChildItem -Recurse src -Filter *.java).FullName
    java -cp "out;lib/sqlite-jdbc-3.53.4.0.jar" com.sce.Main

Linux / Mac:

    javac -encoding UTF-8 -cp lib/sqlite-jdbc-3.53.4.0.jar -d out $(find src -name "*.java")
    java -cp out:lib/sqlite-jdbc-3.53.4.0.jar com.sce.Main

Phir `docs` folder ko kisi web server se kholo (VS Code Live Server, ya `python -m http.server 5500 -d docs`).

## Environment variables

| Naam | Kaam |
|---|---|
| SCE_AI_API_KEY | Gemini key (sirf hosting settings mein, code mein kabhi nahi) |
| GOOGLE_CLIENT_ID | Google login ke liye; khali ho to button nahi dikhta |
| DB_PATH | SQLite file ka path |
| SANDBOX | 1 = user code "nobody" user se chale (Linux + root). Dockerfile mein on hai |
| EXEC_TIMEOUT_MS | Program ka time limit, default 10000 |

## Google login

1. Google Cloud Console mein OAuth Client ID banao (type: Web application).
2. Authorized JavaScript origins mein apni site ka address aur `http://localhost:5500` daalo.
3. Client ID ko `GOOGLE_CLIENT_ID` mein daalo.

## Render par deploy

- Persistent disk jodo, mount path `/app/data`. Disk ke bina har redeploy par accounts aur history mit jayenge.
- Deploy ke baad logs mein "sandbox is OFF" ya "SANDBOX=1 but ..." na ho.

## Jo abhi nahi hai

- Sandbox network band NAHI karta; user code internet use kar sakta hai.
- Bahar ki libraries, multiple files aur GUI programs.
- Ek saath sirf 4 live console runs; program 2 minute baad band ho jata hai.
- Purane (bina login wale) history records kisi account mein nahi dikhte.
