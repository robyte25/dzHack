# dzHack

`dzHack` is a simple Deezer downloader powered by the `deemix` library in Python. 

You can use it with any type of client — this repository includes examples for both an **Android application** and a **desktop website**. The client apps are lightweight and do not communicate directly with Deezer's servers; instead, they connect to a hosted Render Web Service (for example, `https://dzhack.onrender.com`).

---

## How It Works

1. **Request:** A client (Android app, web page, or custom script) sends a download request to the Python backend (`server.py`).
2. **Processing:** The server resolves short links (`link.deezer.com`, `deezer.page.link`), authenticates with Deezer via an ARL token, generates the download object using `deemix`, and saves the files into `OUTPUT_DIR`.
3. **Retrieval:** Clients can inspect available files via `/files` and fetch individual tracks via `/file?name=...`.

---

## API Endpoints

* **`GET /health`**  
  Returns the current service status and active port:
  ```json
  {
    "status": "running",
    "port": 10000
  }
  ```

* **`POST /download`**  
  Starts a download job using a JSON payload:
  ```json
  {
    "url": "https://link.deezer.com/s/...",
    "arl": "optional_override_arl",
    "bitrate": "1"
  }
  ```

* **`GET /files`**  
  Lists all files currently stored in the output directory.

* **`GET /file?name=<relative_path>`**  
  Streams a specific file safely from the output directory.

* **`OPTIONS *`**  
  Handles CORS preflight requests for browser-based clients.

---

## Configuration & Deployment (Render)

### Environment Variables

| Variable | Description | Default |
| :--- | :--- | :--- |
| `DEEZER_ARL` | Default Deezer ARL token used if no `arl` is provided in the `POST /download` request body. | *None (Required)* |
| `PORT` | The port on which the server listens. | `10000` |
| `DZHACK_OUTPUT_DIR` | Output directory path for downloaded audio files. | `./dzhack_downloads` |

### Deployment Notes

* **Server Region:** Depending on your Deezer account and catalog/license availability, hosting the backend in a matching region (e.g., *Europe / Frankfurt* for EU accounts) helps avoid region-related stream or playback issues.
* **Free Tier Cold Starts:** When using free hosting tiers on Render, cold starts after idle periods can cause the initial request to take significantly longer.

---

## Repository Contents

* **Backend (`server.py`):** Python HTTP server wrapping `deemix` with short-link resolution, safe file serving, and CORS headers.
* **Android App:** Lightweight mobile client for sending requests to the Render backend and downloading the resulting files.
* **Web Client:** Single-page HTML interface for desktop browsers that interacts directly with the backend endpoints.

---

## Disclaimer

> **Note:** Use this project strictly with content you have the legal right to download, and always in accordance with applicable terms of service and local copyright laws.

Coded by RK/ES/BW/DE
