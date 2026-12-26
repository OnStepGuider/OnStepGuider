"""Human-readable local report and a concise GitHub Actions job summary."""
from html import escape
import json
import os
from pathlib import Path


def write_report(out: Path, data: dict):
    data["ok"] = not data["errors"]
    (out / "report.json").write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    status = "通过" if data["ok"] else "失败"
    title = f"OnStepGuider · {data['mode']} · {status} · {data['seconds']} s"
    summary = [f"## {title}", "", "| 测试 | 通过 | 失败 | 跳过 |", "|---|---:|---:|---:|"]
    rows, notes = [], []
    excluded = {"jvm": {"Android", "GUI"}, "quick": {"Android", "GUI"}, "device": {"GUI"}, "gui": {"Android"}}
    for name in ("App JVM", "Simulator JVM", "Android", "GUI"):
        suite = data["tests"].get(name)
        if not suite:
            label = "本模式不运行" if name in excluded.get(data["mode"], ()) else "未运行或无结果"
            rows.append([name, label, "—", "—"])
            continue
        rows.append([name, suite["passed"], len(suite["failed"]), len(suite["skipped"])])
        notes.extend(f"失败 · {item}" for item in suite["failed"])
        notes.extend(f"跳过 · {item}" for item in suite["skipped"])
    for row in rows:
        summary.append("| " + " | ".join(map(str, row)) + " |")

    info = [data["utc"], data.get("commit", "Git 未知")]
    for suite, label in (("App JVM", "相机与导星"), ("Simulator JVM", "双镜观测")):
        matrix = data["tests"].get(suite, {}).get("matrix")
        if matrix:
            info.append(f"{label}模拟 · 通过 {matrix['passed']} · 失败 {len(matrix['failed'])} · "
                        f"跳过 {len(matrix['skipped'])}（已计入 {suite}）")
            for case in (matrix["failed"] + matrix["skipped"])[:5]:
                info.append(f"待复现 · {case}")
    stationary = data["tests"].get("App JVM", {}).get("stationary")
    if stationary:
        info.append(f"固定星回归 · 通过 {stationary['passed']} · 失败 {len(stationary['failed'])} · "
                    f"跳过 {len(stationary['skipped'])} · 缺失 {len(stationary['missing'])} · "
                    f"重复 {len(stationary['duplicate'])}（已计入 App JVM）")
        for key, label in (("failed", "失败"), ("skipped", "跳过"), ("missing", "缺失"), ("duplicate", "重复")):
            info.extend(f"{label} · {case}" for case in stationary[key])
    if data["mode"] == "jvm":
        info.append(f"{data['variant']} · 仅检查 App 和仿真模块的 JVM 测试")
    if data.get("reused_jvm"):
        info.append(f"复用同一提交的 JVM 测试 · {data['reused_jvm']}")
    if data.get("dirty"):
        info.append(f"本地有改动，含 {data['untracked_inputs']} 个未跟踪输入，提交号仅供参考")
    if "lint" in data:
        lint = data["lint"]
        info.append(f"Lint · 新错误 {lint['errors']} · 警告 {lint['warnings']}")
        info.extend(lint["baseline"])
    if "apk" in data:
        apk = data["apk"]
        info.extend([f"Debug {apk['version']} ({apk['code']}) · 签名已验证 · ARM64 库 {len(apk['arm64'])} 个",
                     f"SHA-256 {apk['sha256']}"])
    if data.get("home"):
        info.append("模拟器已安装包与构建产物一致，首页启动和导星预览布局检查通过。")
    info.append("本次未验证实体相机或赤道仪。")
    summary.extend(["", *[f"- {escape(line)}" for line in info]])
    flows = []
    if data.get("gui"):
        summary.extend(["", "### GUI", ""])
        for case in data["gui"]:
            label = f"{case['title']} · {case['status']}"
            if "seconds" in case:
                label += f" · {case['seconds']} s"
            summary.append(f"- {label}")
            steps = "".join(f"<li>{escape(step)}</li>" for step in case.get("steps", []))
            prefix = "gui-" + case["name"]
            evidence = " · ".join(
                f'<a href="{prefix}.{ext}">{title}</a>'
                for ext, title in (("log", "原始记录"), ("png", "界面截图"), ("logcat.txt", "Android 日志"))
                if (out / f"{prefix}.{ext}").is_file()
            )
            opened = "" if case["status"] == "通过" else " open"
            flows.append(f"<details{opened}><summary>{escape(label)}</summary><ol>{steps}</ol>{evidence}</details>")
    if data["errors"]:
        summary.append("- 验证失败，详见 report.json 和构建日志。")
    markdown = "\n".join(summary) + "\n"
    print(markdown)
    if os.getenv("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as file:
            file.write(markdown)
    for error in data["errors"]:
        print(error)
    files = sorted(path.name for path in out.iterdir() if path.is_file())
    links = " · ".join(f'<a href="{name}">{name}</a>' for name in files)
    table = "".join("<tr>" + "".join(f"<td>{escape(str(v))}</td>" for v in row) + "</tr>" for row in rows)
    detail = "".join(f"<li>{escape(v)}</li>" for v in data["errors"] + notes)
    meta = "".join(f"<p>{escape(v)}</p>" for v in info)
    page = f"""<!doctype html><html lang="zh"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>{title}</title><style>
body{{font:16px/1.55 system-ui;margin:5vh auto;padding:0 4%;max-width:870px;color:#203044;overflow-wrap:anywhere}}
h1{{font-size:1.5em;color:{'#146556' if data['ok'] else '#a32533'}}}
table{{width:100%;border-collapse:collapse;text-align:left}} th,td{{border-bottom:1px solid #dae2ec;padding:10px}}
th{{background:#eef3fa}}p{{margin:.35em 0}}a{{color:#155cb6}}
details{{border-top:1px solid #dae2ec;padding:10px 0}}summary{{cursor:pointer}}
</style><h1>{title}</h1><table><tr><th>测试</th><th>通过</th><th>失败</th><th>跳过</th></tr>
{table}</table><ul>{detail}</ul>{meta}{''.join(flows)}<hr>{links}</html>"""
    (out / "index.html").write_text(page, encoding="utf-8")
    print(out / "index.html")
