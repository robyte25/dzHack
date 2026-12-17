# dzHack

**dzHack** is an application that lets you download music directly from Deezer. It is a rewrite of the Python library **Deemix**.

## 🚀 What's New
Since the latest major update, **dzHack no longer relies on external backend servers** (such as Render). Everything now runs **100% locally** on your device for better speed, privacy, and reliability.

## ✨ Features
- **Fully Local Execution:** No external servers or third-party hosting required.
- **Automatic Link Detection:** Automatically detects Deezer download and share links.
- **Comprehensive Support:** Download individual **tracks**, full **albums**, and **playlists** (including user-generated playlists, provided they are set to **public**).
- **Organized File Management:** Automatically sorts your downloads into structured folders.

## 📖 How to Use
1. Open **Deezer** and find the song, album, or playlist you want to download.
2. Tap on **Share** and select **Copy to clipboard** (or the equivalent option).
3. **dzHack** will automatically detect the link from your clipboard and start the download.

## 📂 Output Structure
All downloaded files are saved to your `Music/dzHack` directory:
- **Single Tracks:** Saved directly inside `Music/dzHack/`
- **Albums:** Saved inside a dedicated subfolder `Music/dzHack/<Album Name>/`
- **Playlists:** Saved inside a dedicated subfolder `Music/dzHack/<Playlist Name>/`

## ⚠️ Note
To download user-generated playlists, make sure the playlist's privacy setting is set to **public** in Deezer.

---
*Based on [Deemix](https://deemix.app/).*

