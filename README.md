# dzHack

`dzHack` is a simple Deezer downloader powered by the `deemix` library in Python. 

You can use it with any type of client — this repository includes examples for both an **Android application** and a **desktop website**. The client apps are lightweight and do not communicate directly with Deezer's servers; instead, they connect to a hosted Render Web Service (for example, `https://onrender.com`).

---

## How It Works

1. **Request:** A client (Android app, web page, or custom script) sends a download request to the Python backend (`server.py`).
2. **Processing:** The server resolves short links (`https://deezer.com`, `deezer.page.link`), authenticates with Deezer via an ARL token, generates the download object using `deemix`, and saves the files into `OUTPUT_DIR`.
3. **Retrieval:** Clients can inspect available files via `/files` and fetch individual tracks via `/file?name=...`.

---

## Getting Your Own Deezer ARL Token

To authenticate with Deezer, you need your personal **ARL token** from your browser cookies. Follow these steps to get it:

1. Open your desktop web browser (Chrome, Edge, Firefox, Brave, etc.) and log in to your account at [deezer.com](https://deezer.com).
2. Press **`F12`** on your keyboard (or right-click anywhere on the page and select **Inspect** / **Untersuchen**) to open the browser's **Developer Tools (DevTools)**.
3. Navigate to the storage/application tab:
   * **Chrome / Edge / Brave:** Click on the **Application** tab in the top menu (you may need to click `>>` to see it), then expand **Cookies** on the left sidebar and select `https://deezer.com`.
   * **Firefox:** Click on the **Storage** tab in the top menu, expand **Cookies** on the left sidebar, and select `https://deezer.com`.
4. Look through the list of cookies for the one named **`arl`**.
5. Click on the **`arl`** entry and copy its long alphanumeric **Cookie Value** (usually around 192 characters long). *Keep this token private, as it grants access to your Deezer account.*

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
    "url": "https://deezer.com...",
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

### Server Region & Self-Hosting Note

> **Important:** The default hosted Render instance (`https://onrender.com`) is located in **Germany (Frankfurt / EU)**. 
> 
> Because Deezer enforces regional licensing and catalog restrictions, using an ARL token from a different country with a German server can lead to playback, stream, or region-lock errors. **If you are located outside of Germany/EU, it is strongly recommended that you host your own instance of this backend** (for example, using a free tier on [Render](https://render.com)) and select a server region that matches your own country/account region.

### Environment Variables

| Variable | Description | Default |
| :--- | :--- | :--- |
| `DEEZER_ARL` | Default Deezer ARL token used if no `arl` is provided in the `POST /download` request body. | *None (Required)* |
| `PORT` | The port on which the server listens. | `10000` |
| `DZHACK_OUTPUT_DIR` | Output directory path for downloaded audio files. | `./dzhack_downloads` |

### Deployment Notes

* **Free Tier Cold Starts:** When using free hosting tiers on Render, the server spins down after periods of inactivity. Cold starts can cause the first request after an idle period to take up to 30–60 seconds.

---

## Repository Contents

* **Backend (`server.py`):** Python HTTP server wrapping `deemix` with short-link resolution, safe file serving, and CORS headers.
* **Android App:** Lightweight mobile client for sending requests to the Render backend and downloading the resulting files.
* **Web Client:** Single-page HTML interface for desktop browsers that interacts directly with the backend endpoints.

---

## Disclaimer

> **Note:** Use this project strictly with content you have the legal right to download, and always in accordance with applicable terms of service and local copyright laws.

Coded by RK/ES/BW/DE
