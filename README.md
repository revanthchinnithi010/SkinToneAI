# SkinToneAI

Android-first, offline-oriented video skin-retouching project.

## Current status
This first source commit is a buildable Android foundation: local video selection and playback preview are implemented. **AI skin-only segmentation, temporal mask stabilization, skin controls, and processed MP4 export are not implemented yet.** This is not yet a finished retouching app.

## Build
- Android Studio
- JDK 17
- Android SDK 35

Open this repository in Android Studio and build the `app` configuration. GitHub Actions builds a debug APK and uploads it as an artifact.

## Planned pipeline
1. MediaPipe Selfie Multiclass segmentation (face/body skin classes only).
2. Stabilize masks between adjacent video frames.
3. Feather edges and protect hair, clothing, stones, embroidery and accessories.
4. Apply adjustable tone, brightness and smoothing only inside the skin mask.
5. Encode and export MP4 locally on-device.

Video selection and preview are local. No cloud processing is included.
