# Bedrock Overlay Companion (Android Studio Project)

A lightweight Kotlin Android app that launches your installed copy of **Minecraft: Bedrock Edition** (`com.mojang.minecraftpe`), imports `.mcaddon` / `.mcpack` / `.mcworld` files, and adds a draggable **floating in-game quick menu** overlay (commands + Nether portal calculator).

## How to Build the APK

### Option 1: Android Studio (PC / Mac)
1. Extract this zip folder.
2. Open the folder in **Android Studio**.
3. Wait for Gradle sync to finish.
4. Click **Build > Build Bundle(s) / APK(s) > Build APK(s)**.
5. Copy `app/build/outputs/apk/debug/app-debug.apk` to your phone and install it.

### Option 2: GitHub Actions (No PC needed)
1. Create a new GitHub repository and upload all files from this folder (including `.github/workflows/build-apk.yml`).
2. Open the **Actions** tab, wait for **Build Android Debug APK** to finish.
3. Download `bedrock-overlay-debug-apk`, unzip it, and install `app-debug.apk` on your phone.

## Using It
1. Open **Bedrock Overlay** on your phone.
2. Tap **1. Allow Display Over Other Apps** and toggle permission on.
3. Tap **2. Start Floating In-Game Menu**.
4. Tap **PLAY MINECRAFT BEDROCK** and drag/tap the green **MC** button while playing.
