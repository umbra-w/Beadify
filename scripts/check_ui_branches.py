"""Beadify Android 35 emulator smoke tests. Run on a disposable, freshly installed AVD.

python scripts/check_ui_branches.py emulator-5582
"""
import argparse
import json
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

from run_full_feature_e2e import MAIN_ACTIVITY, PACKAGE

OUT = Path(__file__).resolve().parents[1] / "app/build/compare/ui-branches"
EDITOR = r"图纸 \d+×\d+"
HOME = "导入图片"


def adb(*args):
    return subprocess.run(["adb", "-s", serial, *args], capture_output=True,
                          check=True, timeout=25).stdout


def sh(cmd):
    return adb("shell", cmd).decode("utf-8", "replace").strip()


def refresh():
    global nodes
    for _ in range(3):
        xml = sh("uiautomator dump /data/local/tmp/beadify.xml >/dev/null && cat /data/local/tmp/beadify.xml")
        if "</hierarchy>" in xml:
            xml = xml[xml.index("<hierarchy"):xml.index("</hierarchy>") + 12]
            nodes = list(ET.fromstring(xml).iter("node"))
            (OUT / "latest.xml").write_text(xml, encoding="utf-8")
            return
        time.sleep(.2)
    raise AssertionError(xml[-300:])


def bounds(n):
    return list(map(int, re.findall(r"-?\d+", n.get("bounds"))))


def center(n):
    l, t, r, b = bounds(n)
    return (l+r)//2, (t+b)//2


def label(n):
    return n.get("text") or n.get("content-desc") or n.get("resource-id").split("/")[-1]


def labels():
    return " / ".join(label(n) for n in nodes if label(n))[:700]


def all_nodes(pattern):
    return [n for n in nodes if re.fullmatch(pattern, label(n), re.S)
            and bounds(n)[3] - bounds(n)[1] > 4 and bounds(n)[2] - bounds(n)[0] > 3]


def find(pattern):
    matches = all_nodes(pattern)
    if not matches:
        raise AssertionError(f"missing {pattern} on {labels()}")
    return matches[0]


def check(ok, case):
    if not ok:
        raise AssertionError(f"{case}: {labels()}")
    record("pass", case)


def record(status, case):
    print(status, case, flush=True)
    with (OUT / "results.jsonl").open("a", encoding="utf-8") as out:
        out.write(json.dumps(dict(suite=suite, status=status, case=case),
                             ensure_ascii=False) + "\n")


def screenshot(name):
    (OUT / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p"))


def expect(pattern, case=None):
    for _ in range(2):
        refresh()
        if all_nodes(pattern):
            if case:
                record("pass", case)
            return find(pattern)
    raise AssertionError(f"{case or pattern}: {labels()}")


def tap(x, y):
    sh(f"input tap {x} {y}")
    time.sleep(.16)


def click(pattern):
    tap(*center(find(pattern)))


def back():
    sh("input keyevent BACK")
    time.sleep(.24)


def scroll(down=True):
    start, end = (900, 380) if down else (380, 900)
    sh(f"input swipe 452 {start} 452 {end} 325")


def seek(pattern, down=True):
    for _ in range(4):
        if all_nodes(pattern):
            return find(pattern)
        scroll(down)
        refresh()
    return find(pattern)


def press(pattern, target, case=None):
    click(pattern)
    return expect(target, case)


def home():
    sh(f"am start -S -W -n {MAIN_ACTIVITY}")
    expect(HOME)


def imports():
    home()
    click(HOME)
    refresh()
    check(nodes[0].get("package") != PACKAGE, "相册选择器")
    back()
    expect(HOME, "取消导入")
    click("拍照")
    refresh()
    check(nodes[0].get("package") != PACKAGE, "拍照入口")
    back()
    expect(HOME, "取消拍摄")
    click("拍照")
    expect(".*(Shutter|shutter|拍摄|拍照|Take photo).*")
    click(".*(Shutter|shutter|拍摄|拍照|Take photo).*")
    expect(".*(完成|Done|Accept|确定|done).*")
    press(".*(完成|Done|Accept|确定|done).*", "确定裁剪", "相机拍摄并确认")
    press("取消", HOME, "取消裁剪")


def enter_text():
    home()
    press("文字拼豆", "文字内容")
    tap(*center(next(n for n in nodes if n.get("class").endswith("EditText"))))
    sh("input text AB")
    time.sleep(.35)
    if "mInputShown=true" in sh("dumpsys input_method"):
        back()
    expect("AB")


def select_text():
    enter_text()
    for font, desc, size in [
        ("方舟像素 12px", "中英日韩全覆盖像素字体", 50),
        ("缝合像素 12px", "中英日韩像素字体.*", 72),
        ("Press Start 2P", "8px.*", 32),
        ("系统默认", "设备默认字体", 24)
    ]:
        click(f"{size} 行")
        press(font, desc, f"{font} / {size} 行")
    press("彩虹", "文字颜色", "彩虹模式")
    press("单色", "文字颜色", "单色模式")
    press("渐变", "起始颜色", "渐变模式")
    scroll()
    refresh()
    for heading, index in [("起始颜色", 2), ("结束颜色", 4)]:
        y = center(find(heading))[1]
        row = [n for n in all_nodes("[A-Z][0-9]+") if y < center(n)[1] < y + 190]
        tap(*center(row[index]))
    for feature in ("描边", "投影"):
        n = seek(feature)
        switch = min((m for m in nodes if m.get("checkable") == "true"),
                     key=lambda m: abs(center(m)[1]-center(n)[1]))
        tap(*center(switch))
        refresh()
        seek(feature + "颜色")
        record("pass", feature + "开启")
    seek("背景填白")
    press("背景填白", "背景用色板.*", "背景填白")
    seek("生成并进入编辑器")
    press("生成并进入编辑器", r"图纸 \d+×24", "文字图纸 24 行")
    screenshot("text-editor")


def tool(name):
    if not all_nodes(name):
        row = next(center(n)[1] for n in nodes if label(n) in
                   ("画笔", "橡皮", "擦除", "替换", "去背景", "清理飞点", "撤回", "重做"))
        start, end = (515, 65) if name in ("清理飞点", "撤回", "重做") else (65, 515)
        sh(f"input swipe {start} {row} {end} {row} 230")
        refresh()
    click(name)


def total():
    return int(label(find("共 [0-9]+ 粒")).split()[1])


def edit():
    expect(EDITOR)
    brush_point = (300, 500)
    count = total()
    tool("橡皮")
    tap(*brush_point)
    expect(f"共 {count-1} 粒", "单格橡皮")
    tool("画笔")
    tap(*brush_point)
    expect(f"共 {count} 粒", "单格画笔")
    tool("擦除")
    tap(*brush_point)
    refresh()
    check(total() < count, "连通擦除")
    tool("撤回")
    expect(f"共 {count} 粒", "撤回")
    tool("重做")
    refresh()
    check(total() < count, "重做")
    tool("撤回")
    expect(f"共 {count} 粒")
    tool("清理飞点")
    expect("已清理.*|未检测到.*", "手动清理飞点")
    tool("去背景")
    refresh()
    check(total() < count, "去背景")
    tool("撤回")
    expect(f"共 {count} 粒")

def replace():
    expect(EDITOR)
    tool("画笔")
    expect("切换")
    colors = all_nodes("[A-Z][0-9]+")
    source, target = label(colors[1]), label(colors[0])
    press(source, "当前画笔：" + source + ".*")
    tool("替换")
    expect("当前画笔（源色）.*")
    click(target)
    expect("已替换.*", "批量替换")
    tool("撤回")
    expect("已撤回")
    press("统计", "颜色统计.*", "查看统计")
    press("排除", "已排除.*", "排除")
    press("统计", EDITOR)
    tool("撤回")
    expect("已撤回", "排除可撤回")
    expect("切换")
    press("切换", "切换拼豆品牌与色板")
    press("Hama Midi.*", "Hama", "跨品牌改色")
    tool("撤回")
    expect("MARD", "撤回恢复原品牌")
    tool("重做")
    expect("Hama", "重做恢复目标品牌")
    tool("撤回")
    expect("MARD")
    click("复位视图")


def board():
    expect(EDITOR)
    press("分板跟做", "板规格")
    for size in (28, 29, 50, 16):
        press(f"{size}×{size}", "第 .* 块（.*", f"{size} 格底板")
    screenshot("board")
    press("放大", "150%", "放大")
    press("缩小", "100%", "缩小")
    press(r"\w+ \d+/\d+", "取消聚焦", "按色号聚焦")
    press("取消聚焦", "全景")
    press("标记该色号完成", "已拼 [1-9].*颗.*", "批量完成色号")
    press("清空本板进度", "已拼 0 / .*颗.*", "重置")
    tap(*center(find("第 1 块板")))
    expect("已拼 1 / .*颗.*", "逐格拼豆")
    press("返回", EDITOR)
    press("分板跟做", "已拼 1 / .*颗.*", "进度重进")
    press("本板全勾", "第 2 块板", "本板全勾并自动推进")


def navigate_board():
    expect("已拼 256 / .*颗.*", "整板进度")
    press("上一板", "取消完成")
    press("下一未完", "第 2 块板", "下一未完")
    press("上一板", "第 1 块板", "上一板")
    press("取消完成", "本板全勾", "取消完成")
    press("下一板", "第 2 块板", "下一板")
    press("1", "第 1 块板", "按编号定位")
    press("返回", EDITOR)


def exported_files(folder):
    return set(sh(f"ls -1 /sdcard/{folder}/PerlerBeads 2>/dev/null || true").splitlines())


def exports():
    expect(EDITOR)
    width, height = map(int, re.findall(r"\d+", label(find(EDITOR))))
    for option, suffix, folder, pitch in [
        ("带 Key 图纸 PNG", ".png", "Pictures", None),
        ("图纸 PDF.*", ".pdf", "Download", "2.6"),
        ("图纸 PDF.*", ".pdf", "Download", "5.0"),
        ("颜色统计图 PNG", ".png", "Pictures", None),
        ("采购清单 CSV", ".csv", "Download", None),
        ("图纸 CSV.*", ".csv", "Download", None)
    ]:
        before = exported_files(folder)
        press("导出", "带 Key 图纸 PNG")
        if pitch:
            click(pitch + "mm.*")
            expect("图纸 PDF.*" + pitch + "mm.*")
        click(option)
        for _ in range(25):
            time.sleep(.25)
            files = [name for name in exported_files(folder) - before
                     if name.endswith(suffix) and not name.startswith(".")]
            if files:
                break
        if not files:
            refresh()
            raise AssertionError("export missing " + option + " " + labels())
        name = files[0]
        adb("pull", f"/sdcard/{folder}/PerlerBeads/{name}", str(OUT / name))
        data = (OUT / name).read_bytes()
        if suffix == ".png":
            check(data.startswith(b"\x89PNG") and b"IEND" in data[-16:], name)
        elif suffix == ".pdf":
            check(data.startswith(b"%PDF") and b"%%EOF" in data[-30:] and pitch in name, name)
        elif option.startswith("采购"):
            check("数量" in data.decode("utf-8"), name)
        else:
            lines = data.decode("utf-8-sig").strip().splitlines()
            check(len(lines) == height and all(len(line.split(",")) == width for line in lines), name)
        if "统计" in option or suffix == ".csv":
            time.sleep(.4)
            back()
        expect(EDITOR)


def project():
    expect(EDITOR)
    press("保存项目", "保存为项目")
    press("取消", EDITOR, "取消保存")
    press("保存项目", "保存为项目")
    press("保存", "已保存到我的项目", "保存项目")
    tool("橡皮")
    tap(300, 500)
    press("返回", "保存修改后再返回？")
    press("继续编辑", EDITOR, "继续编辑")
    back()
    expect("保存修改后再返回？")
    press("保存并返回", "保存为项目")
    name = label(find("拼豆_.*"))
    press("保存", "文字拼豆", "保存并返回")
    press("返回", HOME)
    press("我的项目", name)
    press(name, EDITOR, "打开项目")
    tool("画笔")
    tap(300, 500)
    press("返回", "保存修改后再返回？")
    press("放弃修改", "我的项目", "放弃修改")
    press("删除", "删除项目？")
    press("取消", "我的项目", "取消删除")
    press("删除", "删除项目？")
    find(f"“{name}”删除后无法恢复。")
    press("删除", "我的项目", "确认删除")
    press("返回", HOME)


def palette():
    home()
    seek("编辑")
    press("编辑", "色板与豆仓")
    click("COCO")
    press("全不选", "活动色板 .0/291.", "色板全不选")
    press("我的豆仓.*", "清空库存")
    press("清空库存", "我的豆仓 .0/291.", "清空库存")
    press("返回", HOME)
    seek("编辑")
    press("编辑", "活动色板 .291/291.", "返回不保存色板")
    check(bool(all_nodes("我的豆仓 .291/291.")), "返回不保存库存")
    for brand, size in [("Artkal S.*", 199), ("Artkal C.*", 174), ("Artkal A.*", 145),
                        ("Perler 标准色.*", 103), ("Hama Midi.*", 92)]:
        for _ in range(5):
            if all_nodes(brand) and bounds(find(brand))[2] - bounds(find(brand))[0] > 36:
                break
            row = find("国内通用.*|Artkal .*|Perler 标准色.*|Hama Midi.*")
            y = center(row)[1]
            sh(f"input swipe 486 {y} 138 {y} 455")
            refresh()
        press(brand, f"活动色板 .{size}/{size}.", brand)
    press("我的豆仓.*", "清空库存")
    press("清空库存", "我的豆仓 .0/92.")
    press("保存并应用", HOME, "保存豆仓")
    seek("编辑")
    press("编辑", "我的豆仓 .0/92.", "保留 Hama 库存")
    press("我的豆仓.*", "全选入库")
    press("全选入库", "我的豆仓 .92/92.", "全选入库")
    press("国内通用.*", "我的豆仓 .291/291.", "跨品牌库存独立")
    press("保存并应用", HOME)


def csv_round_trip():
    home()
    seek("导入图纸 CSV")
    click("导入图纸 CSV")
    refresh()
    back()
    expect("导入图纸 CSV", "取消选择文件")
    for filename, page in [("拼豆采购清单.*", "导入图纸 CSV"), ("拼豆图纸_.*csv", EDITOR)]:
        seek("导入图纸 CSV")
        click("导入图纸 CSV")
        refresh()
        if not all_nodes(filename):
            click("Show roots|显示根目录|.*导航抽屉.*|菜单|Open navigation drawer")
            expect("Downloads|下载.*")
            press("Downloads|下载.*", "PerlerBeads")
            click("PerlerBeads")
            refresh()
        press(filename, page, filename)
        screenshot("csv-import" if page == EDITOR else "csv-wrong-file")


def run():
    global suite, serial
    cases = dict(imports=imports, text=select_text, edit=edit, replace=replace, board=board, navigate=navigate_board,
                 exports=exports, project=project, csv=csv_round_trip, palette=palette)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial", help="Disposable emulator only")
    parser.add_argument("suites", nargs="*")
    args = parser.parse_args()
    serial = args.serial
    if not re.fullmatch(r"emulator-\d+", serial):
        parser.error("Use an emulator serial")
    OUT.mkdir(exist_ok=True, parents=True)
    for suite in args.suites or cases:
        try:
            cases[suite]()
            record("pass", "suite completed")
        except Exception as exc:
            screenshot("failure-" + suite)
            record("fail", str(exc))
            raise


if __name__ == "__main__":
    run()
