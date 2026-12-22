# Android Test

Native Kotlin Android app using XML Views. Minimum Android 8.0 (API 26).

## Digit recognition

Open Digit recognition from Home, draw a digit, then tap Recognize. The app
shows the three highest softmax scores and works offline. Scores are model
outputs and may be unreliable for unusual handwriting.

The network has 784 inputs, 64 ReLU hidden units and 10 outputs. GitHub Actions
trains it on MNIST using `tools/TrainMnist.java` and caches the resulting
weights by training source hash. The build log reports accuracy on the MNIST
test set. The model is packaged in the APK. Training requires no local setup.
The dataset is from the [CVDF MNIST mirror](https://github.com/cvdfoundation/mnist).

## Windows usage

From the repository directory:

| Command | Action |
| --- | --- |
| `./build.ps1` | Commit project changes, push, wait for the matching build and download APK |
| `./build.ps1 -Build` | Push changes and start a build; do not wait |
| `./build.ps1 -Status` | Check the recorded build |
| `./build.ps1 -Download` | Download the recorded successful build |
| `./build.ps1 -Logs` | Save the recorded run logs and show a short summary |

Git is required. GitHub API access uses `GH_TOKEN` or `GITHUB_TOKEN`, an existing
GitHub CLI login, or a cached Git credential. The account needs repository write
access to push and Actions access to read builds and artifacts. Configure Git
commit identity or sign in with an account that exposes its GitHub identity.
No Android SDK is needed locally.

APKs are saved under `dist/<run-id>/`; logs are saved under `logs/`.
Artifacts expire after seven days and require repository read access.
GitHub Releases can provide a stable asset link, but creating a release is a
separate publishing decision. No releases are created by this workflow.

The last run is recorded in `.build-state.json` so status and download can
resume after an interruption. If a build fails, fix the reported error and run
the build again.
