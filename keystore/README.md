# 固定调试签名（CI 用）

`lanremote-debug.jks` 是**故意提交进仓库**的调试签名，让 GitHub Actions 每次构建出来的 APK
签名一致，从而可以 `adb install -r` 覆盖升级（GitHub runner 每次都是新环境，默认 debug
keystore 每次不同，会导致 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`）。

| 项 | 值 |
| --- | --- |
| 文件 | `lanremote-debug.jks` |
| 类型 | JKS |
| alias | `lanremote` |
| storePassword | `android` |
| keyPassword | `android` |
| 算法 | RSA 2048 / SHA256withRSA |
| 有效期 | 30 年 |

两个模块的 `build.gradle` 只有在检测到该文件时才启用它，文件缺失时回退到默认 debug 签名。

## 安全提示

- 这是**公开的调试密钥**，只能用于内部/自用分发（局域网白板控制这种场景），**不要用于 Google Play 或对外正式发布**。
- 正式发布请新建自己的 release keystore，把 base64 后的内容放进 GitHub Secrets，并在 workflow 里解码后
  通过环境变量传给 Gradle；换了签名之后必须**先卸载旧版本**再安装。
