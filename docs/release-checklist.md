# 开源发布清单

这份清单从「代码已经跑通」走到「GitHub 上能下载、主站上有入口」。按顺序做，每步都能单独验证。

## 0. 决策：仓库放哪

当前工程在 `Feature/04-execution/tools/tapflow`，这是工作副本。

开源仓库建议单独放在 `~/GitHub/tapflow`，和 `ai-graph`、`next-blog`、`microinteraction` 并列。两个目录不要长期并存，否则容易改错版本。

**推荐做法**：把当前工程整体移动到 `~/GitHub/tapflow`，在 Feature 里留一个 `04-execution/tools/tapflow.md` 说明「源码已迁至 ~/GitHub/tapflow」。

## 1. 提交前的清理

```bash
cd ~/GitHub/tapflow

# 必须不存在（含本机 SDK 路径）
ls local.properties

# 这些目录不进仓库
rm -rf .gradle .kotlin build app/build

# 确认没有个人数据
grep -rn "gaolimin/Library" . --include="*.kts" --include="*.xml" || echo "clean"
```

检查 `.gitignore` 已经覆盖：`.gradle/`、`build/`、`local.properties`、`.idea/`、`.kotlin/`、`*.jks`、`*.keystore`。

> `local.properties` 里有 `sdk.dir=/Users/xxx/Library/Android/sdk`，提交上去会暴露本机路径，也会让别人的构建报错。

## 2. 本地初始化

```bash
cd ~/GitHub/tapflow
git init -b main
git add .
git status                 # 逐个确认没有不该提交的文件
git commit -m "初始提交：循迹 v0.11"
```

## 3. 在 GitHub 建仓

两种方式，任选：

**网页建**（推荐，能顺手设置描述）
1. https://github.com/new
2. 仓库名 `tapflow`
3. 描述：`把几笔点击和滑动录下来，让它一直循环执行。Android 无障碍手势录制与循环工具。`
4. 选择 Public，**不要**勾选初始化 README / .gitignore / LICENSE（本地已经有了）
5. 创建后按页面提示推送

**命令行建**（需要 `gh` 已登录）

```bash
gh repo create tapflow --public --source=. --remote=origin --push
```

手动推送等价于：

```bash
git remote add origin git@github.com:leongaooo/tapflow.git
git push -u origin main
```

> 这个仓库存的是纯代码 + 文档，远端用 SSH 不受代理影响，比 `ai-graph` 那套 HTTPS 代理配置简单。

## 4. 仓库设置（建完立刻做，10 分钟）

在仓库 Settings 里：

| 项目 | 填什么 |
|---|---|
| Description | 同上面的仓库描述 |
| Website | `https://www.leongao.me/projects/tapflow`（主站页面做好后填） |
| Topics | `android` `accessibility-service` `automation` `kotlin` `gesture` `no-root` |
| Social preview | 上传 `docs/images/social-preview.png` |
| Features | 关掉 Wiki 和 Projects（项目小，用不上） |

Topics 决定别人能不能搜到你，别省。

## 5. 打 Release 并上传 APK

### 先解决签名

现在 `app/build.gradle.kts` 用的是 debug 签名，能装但不适合长期分发。

生成一个固定 keystore（只做一次，之后所有版本都用它）：

```bash
keytool -genkeypair -v \
  -keystore ~/.android/tapflow-release.jks \
  -alias tapflow \
  -keyalg RSA -keysize 2048 -validity 10000
```

然后新建 `keystore.properties`（**已在 .gitignore 里，不会提交**）：

```properties
storeFile=/Users/<you>/.android/tapflow-release.jks
storePassword=***
keyAlias=tapflow
keyPassword=***
```

在 `app/build.gradle.kts` 的 `android {}` 里加：

```kotlin
val keystorePropsFile = rootProject.file("keystore.properties")
if (keystorePropsFile.exists()) {
    val props = java.util.Properties().apply { load(keystorePropsFile.inputStream()) }
    signingConfigs {
        create("release") {
            storeFile = file(props.getProperty("storeFile"))
            storePassword = props.getProperty("storePassword")
            keyAlias = props.getProperty("keyAlias")
            keyPassword = props.getProperty("keyPassword")
        }
    }
}

buildTypes {
    release {
        isMinifyEnabled = false
        signingConfig = signingConfigs.findByName("release")
    }
}
```

```bash
./gradlew assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

> **keystore 丢了就再也发不了能覆盖安装的更新**，务必单独备份一份到密码管理器或私有存储。

### 发布

```bash
git tag v0.11
git push origin v0.11
```

在 GitHub 上：Releases → Draft a new release → 选 tag `v0.11` → 标题 `v0.11 多任务管理` → 正文直接抄 `CHANGELOG.md` 里对应段落 → 把 `app-release.apk` 拖进去。

## 6. 接进主站

主站在 `~/GitHub/next-blog`（Vercel → `www.leongao.me`），发布只认 `main` 分支。

要做两件事：

1. **项目列表加一项**：找到现有的项目清单（`/projects` 路由下，参考 `ai-graph` 那条的数据结构），加一条 tapflow：名称、一句话描述、`docs/images/main.png` 或 `social-preview.png` 作封面、链接指向 GitHub 仓库。
2. **案例页**（可选）：`/projects/tapflow`，内容直接改编 README 的「它是什么 / 技术原理 / 已知限制」三段，加上几张截图。

改完：

```bash
cd ~/GitHub/next-blog
git add -A
git commit -m "新增项目：循迹 TraceLoop"
git push origin main   # 约 1 分钟生效
```

上线后回到 GitHub 仓库，把 Website 填成实际地址。

## 7. 发布后 24 小时内要看的

- README 在手机端的 GitHub 页面上排版是否正常（表格、图片宽度）。
- 从零开始按 README 的步骤走一遍：下载 APK → 装 → 开权限 → 录一个任务。**任何一步卡住，说明文档有问题，不是用户的问题。**
- 看仓库的 Traffic 有没有异常来源。

## 8. 后续维护节奏

- 每次发版：改 `CHANGELOG.md` + 升 `versionName`/`versionCode` + 打 tag + 传 APK。
- Issue 里高频出现的机型问题，攒到三条以上再写进 README 的「已知限制」。
- 不接受任何引入网络请求的 PR，这条写在 CONTRIBUTING 里了。