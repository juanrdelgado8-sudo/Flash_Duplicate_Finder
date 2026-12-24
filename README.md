# Flash Duplicate Finder

Android app for finding exact duplicate photos and videos on a Samsung phone and a connected USB drive.

## Features
- Scans phone media and a USB folder selected by the user.
- Compares SHA-256 file hashes, so identical files are found even when names differ.
- Supports common image and video formats exposed by Android media storage.
- Shows duplicate groups and lets you select individual copies to delete.
- Never deletes automatically; phone deletion requires Android's confirmation screen and USB deletion uses document-provider permission.
- Keeps one copy in every duplicate group.

## Build
Open this repository in Android Studio and build the `app` debug variant, or use the GitHub Actions workflow. The APK is published as a workflow artifact.

USB drives must be selected with **Choose USB folder**. Android's system folder picker grants access to that folder.
