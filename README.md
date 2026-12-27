# dzHack

**dzHack** is an Android app for downloading music locally (inspired by **Deemix**), now running **100% locally** without external backend servers.

## 🚀 What's New
- **100% Local Execution:** No external backend servers (such as Render) required.
- **Multi-Platform Support:** Supports tracks, albums, and public playlists (including user-generated ones) from **Deezer**, **Spotify**, **Apple Music**, and **Amazon Music**.
- **Search & Preview:** Built-in search (tracks, albums, playlists) with a configurable result limit, scrollable suggestions, and track selection dialogs for collections.
- **Parallel Foreground Downloads:** Queueing with configurable concurrency, SAF folder picker, and static completion notifications.
- **Stats & Terminal Toggle:** Stats view by default with a floating terminal button (`Copy` and `Clear` icon actions appear only in terminal mode).
- **Settings Auto-Save & DE/EN UI:** ARL presets/custom tokens, concurrency, and search limit auto-save when leaving Settings.

## ✨ Features
- **Local & Private:** Direct local handling with ARL token support.
- **Links & Search:** Supports Deezer, Spotify, Apple Music, and Amazon Music links as well as in-app search filters.
- **Tracks, Albums & Playlists:** Download individual tracks, full albums, and public playlists (including user-generated playlists) with selective track picking for collections.
- **SAF & Auto-Save:** Custom output folder via SAF; numeric settings save automatically on tab/app exit.

## 📖 How to Use
1. Set your **ARL token** (and optional folder/limits) in **Settings**.
2. Paste a link (Deezer, Spotify, Apple Music, or Amazon Music) or enter a search query in **Download**, then pick items or start.
3. Switch between **Stats** and **Terminal** via the floating button; downloads run in the background.

## 📂 Output Structure
Default: `Music/dzHack` (or your chosen SAF folder):
- **Single Tracks:** `Music/dzHack/`
- **Albums:** `Music/dzHack/<Album Name>/`
- **Playlists:** `Music/dzHack/<Playlist Name>/`

## ⚠️ Note
User-generated playlists (on Deezer, Spotify, Apple Music, or Amazon Music) must be set to **public**.

---
*Based on [Deemix](https://deemix.app/).*
