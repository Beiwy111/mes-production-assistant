"""Exercise local MES admin visualizations without submitting any business changes."""
import csv
from pathlib import Path
from playwright.sync_api import sync_playwright, expect

ROOT = Path(__file__).resolve().parents[2]
BASE = "http://127.0.0.1:28090/system/"
DIST = BASE + "distributed?tab="
OPS = BASE + "operations?tab="


def audit(page):
    errors = []
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.set_default_timeout(15000)
    expect.set_options(timeout=15000)
    page.goto(DIST + "topology")
    with (ROOT / "tools/performance/jmeter/accounts.local.csv").open(encoding="utf-8-sig") as f:
        password = next(r["password"] for r in csv.DictReader(f) if r["username"] == "admin")
    page.get_by_placeholder("用户名", exact=True).fill("admin")
    page.get_by_placeholder("密码", exact=True).fill(password)
    page.get_by_placeholder("密码", exact=True).press("Enter")
    page.wait_for_url(lambda url: "/login" not in url)

    def see(text):
        expect(page.locator(".monitor-content")).to_contain_text(text)

    def click(name):
        page.get_by_role("button", name=name, exact=True).first.click()

    page.goto(DIST + "topology")
    expect(page.locator(".live .pulse")).to_have_count(4)
    for key in ["quality", "production", "cache", "graph"]:
        page.get_by_label("业务查询", exact=True).select_option(key)
        click("查询一次")
        expect(page.locator(".lab tbody tr")).to_have_count(["quality", "production", "cache", "graph"].index(key)+2)
    see("图谱一致")
    expect(page.locator(".live .pulse")).to_have_count(6)
    expect(page.locator('[data-group="core"] [data-node]')).to_have_count(20)
    expect(page.locator('[data-group="agents"]')).to_have_count(0)
    expect(page.get_by_role("button", name="放大", exact=True)).to_have_count(0)
    assert page.locator('[data-node="mysql-primary"]').bounding_box()["height"] >= 64
    page.locator('[data-node="mysql-primary"]').click()
    expect(page.locator(".details")).to_contain_text("客户订单")
    page.keyboard.press("Escape")
    expect(page.locator(".details")).to_have_count(0)
    click("多 Agent 助手")
    expect(page.locator('[data-group="core"]')).to_have_count(0)
    expect(page.get_by_label("业务查询", exact=True)).to_have_count(0)
    expect(page).to_have_url(DIST + "topology&view=agents")
    expect(page.locator('[data-group="agents"] [data-node]')).to_have_count(9)
    expect(page.get_by_role("button", name="实时跟踪")).to_have_attribute("aria-pressed","true")
    expect(page.locator('.monitor-mode')).to_contain_text("当前账号")
    expect(page.locator('[data-group="agents"] .agent .pulse')).to_have_count(0)
    click("历史回放")
    expect(page.locator('[data-edge="SUP>SUPPLY"] .pulse')).to_be_attached()
    click("回放调用")
    expect(page.locator('[data-edge="SUP>QUALITY"] .pulse')).to_be_attached()
    expect(page.locator('[data-edge="agent-runtime>EQUIPMENT"] .pulse')).to_be_attached()
    expect(page.locator('[data-edge="agent-runtime>QUALITY"] .pulse')).to_be_attached()
    click("全屏")
    page.locator('[data-node="QUALITY"]').click()
    expect(page.locator(".details")).to_contain_text("质量复核")
    page.keyboard.press("Escape")
    expect(page.locator(".details")).to_have_count(0)
    if page.locator(".topology.full").count():
        click("退出全屏")
    click("展开Dify 编排与执行")
    expect(page.locator('[data-group="dify"] [data-node]').first).to_be_visible()
    page.locator('[data-group="dify"] [data-node]').first.click()
    expect(page.locator(".details")).to_contain_text("mes-dify-local")
    page.keyboard.press("Escape")
    expect(page.locator(".details")).to_have_count(0)
    click("收起Dify 编排与执行")
    expect(page.locator('[data-group="dify"]')).to_have_count(0)
    click("生产执行")
    expect(page.locator('[data-group="agents"]')).to_have_count(0)
    page.get_by_label("回放工单").locator("option").first.wait_for(state="attached")
    page.locator(".stages button").nth(1).click()
    expect(page.locator(".lab tbody tr").first).to_contain_text("RMI")
    expect(page.locator(".history .pulse").first).to_be_attached()
    page.locator(".stages button").nth(6).click()
    expect(page.locator(".lab tbody tr").first).to_contain_text("成品入库")
    see("通知已接收")
    page.mouse.move(1, 1)
    page.wait_for_timeout(500)
    page.screenshot(path=str(ROOT / "tmp/ops-topology-verified.png"))
    link = page.locator(".lab td a").first
    trace_id = link.inner_text()
    link.click()
    expect(page.get_by_label("traceId", exact=True)).to_have_value(trace_id)

    page.goto(DIST + "balance")
    click("发送一次")
    see("已完成 1 次")
    page.get_by_label("历史策略").select_option("fail")
    see("恢复后重新加入")
    page.goto(DIST + "replication")
    see("主从复制延迟")
    see("秒 / 橙色延迟")
    page.goto(DIST + "trace")
    see("请求耗时瀑布图")
    page.goto(DIST + "queue")
    see("已接收")
    page.goto(DIST + "cache")
    click("修改并复查")
    see("新值核对一致")
    page.goto(DIST + "remote")
    see("库存参考")
    click("SOAP 工单追溯")
    see("成品入库")
    click("RMI 库存查询")
    see("库存参考")
    page.goto(DIST + "session")
    see("同一会话已跨节点验证")
    page.goto(DIST + "realtime")
    see("历史回放")
    click("断开并重连")
    see("重连补读")
    page.goto(DIST + "graph")
    see("SQL 来源已核对")
    page.goto(OPS + "overview")
    see("当前节点请求 P95")
    page.goto(OPS + "docker")
    see("mysql-replica")
    page.goto(OPS + "performance")
    see("强制加载")
    page.get_by_label("压测部署").select_option("round-robin")
    see("67 ms")
    page.goto(OPS + "fault")
    see("恢复后重新加入")
    page.goto(BASE + "components")
    see("eventType")
    expect(page.locator(".lab tbody tr").first).to_be_visible()
    with page.expect_download() as download:
        click("导出 Excel")
    assert download.value.path().read_bytes()[:2] == b"PK"
    assert not errors, errors
    print("PASS: 10 distributed views, 5 operations views, component export and trace deep link")


if __name__ == "__main__":
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(headless=True)
        try:
            audit(browser.new_page(viewport={"width": 1600, "height": 1050}))
        finally:
            browser.close()
