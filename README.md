# Android Test

## 中文本地聊天

在首页打开本地聊天机器人，点击下载模型。应用从
[Qwen 官方模型库](https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF)
下载约 1.12 GB 的 Q4_K_M 模型，校验 SHA-256 后保存在应用私有目录。
下载完成后使用 llama.cpp 在手机 CPU 上离线生成回答。对话仅保存在当前页面内存中。
模型为已完成指令训练的公开权重，采用 Apache 2.0 许可。原始训练语料未随模型发布，
本项目没有重新训练该语言模型。小模型可能给出错误答案。

## Mobile Neural Network Lab

Open the lab from Home. Its six stages are available through the five tabs.

1. Designer creates small MLP and CNN classifiers using the tensor engine.
2. Training uses reverse mode differentiation with SGD or Adam. Validation loss
   and accuracy appear after each epoch. Models are saved on the device.
3. Designer shows a layer diagram. Inference displays first layer activations,
   convolution features or attention values.
4. Inference imports single input float32 ONNX models through ONNX Runtime.
   Enter comma separated values or leave the field blank for zeros.
5. Performance compares native CPU and OpenGL ES 3.1 GPU matrix multiplication.
   GPU inference can also be selected for lab networks. ONNX can request NNAPI.
   The device page reports heap, battery temperature and estimated battery power
   when available. NNAPI may use available accelerators or CPU operators.
6. Transformer design uses a four token classifier with attention, residual
   connections and normalization.

Training starts with synthetic data. CSV import accepts 2–2000 rows with no
header, one class column (0 or 1) after 4 features for MLP and Transformer or
16 pixels for CNN. Features must be between 0 and 1. Data is split 80/20.

GPU compute requires OpenGL ES 3.1. NNAPI availability depends on the device
and model. Direct Qualcomm QNN/Hexagon execution is not implemented. Battery
power is a device level estimate, and GPU timing includes context setup and
transfers. The lab is intended for small experiments.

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
