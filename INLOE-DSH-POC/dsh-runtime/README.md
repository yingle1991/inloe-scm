# dsh-runtime

本目录用于安装官方 DSH 运行时。**node_modules 未随包分发**（体量大、且与平台绑定），按下列命令在目标环境安装。

```bash
# 必须使用 Node >= 24.9.0，低于此版本 dsh 二进制会静默退出且不报错
node --version

npm init -y
npm i @deepseek-ai/dsh@0.2.2-rc.5 --no-audit --no-fund

# arm64 平台需要补装该可选原生绑定，否则启动报 "No usable native binding found"
npm i node-addon-require-builtin-linux-arm64-gnu --no-audit --no-fund

# 校验
node ./node_modules/@deepseek-ai/dsh/lib/bin.js --version
# 预期输出：0.2.2-rc.5

node ./node_modules/@deepseek-ai/dsh/lib/bin.js --profile sdk --help
# 预期输出：Serve DeepSeek Harness SDK clients over stdio JSON-RPC.
```

## 与网关连接

```bash
export DSH_BIN="$PWD/node_modules/@deepseek-ai/dsh/lib/bin.js"
export DSH_HOME="$PWD/.dsh-home"      # 一个 Worker 一个 Home，勿复用
export DSH_PROVIDER=deepseek-official  # 实测：只接受这个值，写 deepseek 会 no adapter registered
export DSH_MODEL=deepseek-flash         # 内置目录：deepseek-flash / deepseek-v4-pro
export DEEPSEEK_API_KEY=sk-xxxxxxxx     # 或写入 $DSH_HOME/.credentials.yaml（优先级更高）
cd ../gateway && INLOE_RUNTIME=dsh npm start
```

## 实测备注（0.2.2-rc.5）

- `initialize` 需要 `cwd`；缺 provider 时返回 `-32603 no adapter registered for provider`，属配置问题不是协议问题。
- `sdk` profile 禁用模块热替换，插件或配置变更在下一个进程生效。
- stdout 仅承载换行分隔的 JSON-RPC 帧，插件内任何 `console.log` 都会污染通道，日志必须走 stderr。