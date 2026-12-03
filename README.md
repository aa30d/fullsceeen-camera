# Fullscreen Camera

An Android app that shows a camera full screen and nothing else: no recording, no capturing,
no gallery, no settings screen. It is meant as a live monitor that can be mirrored to a
connected display, kept running with the screen off, or shrunk into a pop-up window while
something else is done on the phone.

## Features

- **Full screen, view only.** The preview fills the window (including behind the camera
  cutout); the system bars are hidden. There is no shutter button and the app has no storage
  or microphone permission.
- **Runs in the background like VLC.** A foreground service keeps the camera streaming when
  the screen is turned off or the app is in the background, so the picture is there again
  instantly when the app comes back. A notification with a *Stop* button is shown while it
  runs.
- **Pop-up window.** The *Pop-up* control switches to picture-in-picture, so the camera stays
  visible in a small floating window over other apps. When it is switched on, leaving the app
  also shrinks it automatically.
- **Connected displays.** The controls hide as soon as a second display is connected. On a
  display that supports presentations (HDMI, USB-C, Miracast) the picture is drawn at the
  native resolution of that display; on plain screen mirroring the mirrored phone screen is
  shown.
- **Aspect ratio.** *Auto* follows the display. The fixed ratios (16:9, 4:3, 1:1, 21:9, 9:16)
  put the picture into a box with that shape, which is useful when the connected display has
  a different shape than the phone.
- **Standard resolutions.** SD (480p), HD (720p), Full HD (1080p), QHD (1440p) and 4K UHD
  (2160p), limited to what the selected camera supports. Lower resolutions carry less data
  per frame and therefore show up with less delay; the app also asks the camera for its
  fastest frame rate.
- **Camera selection.** Front, back and any other camera of the device (including USB
  cameras).
- **Background replacement.** MediaPipe segments the person in real time and the background
  can be replaced with a colour, a gradient or an image picked from the gallery.
- **Controls hide themselves** after five seconds without touch, or on a connected display.
  A tap brings them back.
- **English and Persian only**, following the system language (per-app language is available
  on Android 13 and newer). Dark mode only.

## Building

Every push and pull request is built by GitHub Actions (`.github/workflows/android.yml`).
The workflow produces both build types and uploads them as artifacts:

| Artifact | Content |
| --- | --- |
| `fullscreen-camera-debug` | `app-arm64-v8a-debug.apk`, `app-armeabi-v7a-debug.apk`, `app-universal-debug.apk` |
| `fullscreen-camera-release` | the same three APKs for release, plus `mapping.txt` |

To download them: open the workflow run on GitHub and scroll to *Artifacts*.

Which APK to install: `arm64-v8a` fits virtually every phone made in the last eight years,
`armeabi-v7a` is for old 32-bit devices, and `universal` contains both. The per-ABI APKs are
considerably smaller because the MediaPipe native library is only included once.

To build locally you need JDK 17 and the Android SDK (platform 35):

```sh
./gradlew :app:assembleDebug :app:assembleRelease
```

### Signing the release build

Without any configuration the release APK is signed with the standard Android debug key, so
the artifact can be installed for testing. To sign with your own key, add these repository
secrets:

| Secret | Meaning |
| --- | --- |
| `KEYSTORE_BASE64` | your `.jks` / `.keystore` file, base64 encoded |
| `KEYSTORE_PASSWORD` | password of the keystore |
| `KEY_ALIAS` | alias of the key |
| `KEY_PASSWORD` | password of the key |

## Project layout

```
app/src/main/java/com/aa30d/fullscreencamera/
├── MainActivity.kt                 the only screen: preview, controls, permissions, pop-up
├── CameraService.kt                foreground service and connected display handling
├── ExternalDisplayPresentation.kt  the picture on a connected display
├── camera/
│   ├── CameraEngine.kt             camera (Camera2) and render loop
│   ├── CameraRenderer.kt           OpenGL ES 2.0 drawing and background compositing
│   ├── Segmenter.kt                MediaPipe selfie segmentation
│   ├── Quality.kt                  SD / HD / Full HD / QHD / 4K matching
│   ├── Aspect.kt                   aspect ratio of the preview box
│   ├── Background.kt               colour, gradient or image background
│   └── CameraInfo.kt               one camera of the device
├── ui/ChipView.kt                  one control of the bottom row
└── util/ImageStore.kt              stores the picked gallery image privately
```

The app deliberately uses only platform APIs (Camera2, OpenGL, `Activity`) plus MediaPipe,
without AndroidX, CameraX or Compose, to keep the APK small.

## Third party

`app/src/main/assets/selfie_segmenter.tflite` is the
[MediaPipe Selfie Segmenter](https://ai.google.dev/edge/mediapipe/solutions/vision/image_segmenter)
model (float16, 256×256), licensed under Apache License 2.0. Its SHA-256 is
`191ac9529ae506ee0beefa6b2c945a172dab9d07d1e802a290a4e4038226658b`.
