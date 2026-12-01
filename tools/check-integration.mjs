import fs from "node:fs/promises";
import assert from "node:assert/strict";
const { chromium, expect } = await import(
    process.env.CERBERUS_PLAYWRIGHT_MODULE || "@playwright/test"
);
const meta = JSON.parse(await fs.readFile(process.argv[2], "utf8"));
assert.equal(meta.mode, "fixture");
const base = meta.url,
    checks = [],
    errors = [];
const plugin = await fs.readFile("build/libs/server-copy-1.0.2.jar");
async function request(path, method = "GET", body, token = meta.admin) {
    const response = await fetch(base + path, {
        method,
        headers: {
            Authorization: "Bearer " + token,
            ...(body === undefined
                ? {}
                : { "Content-Type": "application/json" }),
        },
        ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    });
    return {
        status: response.status,
        body: response.status === 204 ? null : await response.json(),
    };
}
async function check(name, run) {
    await run();
    checks.push({ name, passed: true });
    console.log("PASS " + name);
}
async function untilDone() {
    for (let i = 0; i < 100; i++) {
        const { body } = await request("/api/plugins/server-copy/status");
        if (body.job.phase === "error")
            throw new Error(JSON.stringify(body.job));
        if (!body.busy && body.job.phase === "done") return body;
        await new Promise((r) => setTimeout(r, 100));
    }
    throw new Error("Job timeout");
}
const browser = await chromium.launch({
    headless: true,
    executablePath: process.env.CERBERUS_BROWSER,
});
const page = await browser.newPage({
    viewport: { width: 1440, height: 1100 },
    locale: "de-DE",
});
page.on("pageerror", (error) => errors.push(error.message));
let id;
try {
    const existing = await request("/api/plugins/server-copy/status");
    if (existing.status === 200) {
        assert.equal(
            existing.body.snapshots.length,
            0,
            "Use a fresh fixture once a snapshot exists.",
        );
        assert.equal(
            (await request("/api/web/plugins/server-copy/disable", "POST"))
                .status,
            200,
        );
        assert.equal(
            (await request("/api/web/plugins/server-copy", "DELETE")).status,
            200,
        );
    }
    await check(
        "Actual plugin JAR uploads and enables without restart",
        async () => {
            const response = await fetch(
                base + "/api/web/plugins/upload?filename=server-copy.jar",
                {
                    method: "POST",
                    headers: {
                        Authorization: "Bearer " + meta.admin,
                        "Content-Type": "application/java-archive",
                    },
                    body: plugin,
                },
            );
            assert.equal(response.status, 201);
            assert.equal(
                (await request("/api/web/plugins/server-copy/enable", "POST"))
                    .status,
                200,
            );
            assert.equal(
                (await request("/api/plugins/server-copy/status")).status,
                200,
            );
        },
    );
    const authHeaders = { "X-Cerberus-Client": "web" };
    const registered = await page.request.post(base + "/api/auth/register", {
        headers: authHeaders,
        data: {
            username: "Owner",
            password: "Only a local fixture password!",
            setupCode: meta.setup,
        },
    });
    assert.equal(registered.status(), 201);
    const loggedIn = await page.request.post(base + "/api/auth/login", {
        headers: authHeaders,
        data: {
            username: "Owner",
            password: "Only a local fixture password!",
            remember: true,
        },
    });
    assert.equal(loggedIn.status(), 200);
    await page.goto(base);
    await page
        .getByRole("navigation", { name: "Hauptnavigation" })
        .getByRole("link", { name: "Server Copy", exact: true })
        .click();
    await expect(
        page.locator('[data-plugin-page="server-copy/control"]'),
    ).toHaveAttribute("aria-busy", "false");
    await check(
        "Web page captures a full-client snapshot and displays it",
        async () => {
            await page
                .getByLabel("Server-Host", { exact: true })
                .fill("source.invalid");
            await page
                .getByLabel(/^Server-Passwort/)
                .fill("Private fixture password");
            await page
                .getByLabel("Vorlagenname", { exact: true })
                .fill("Community fixture");
            await page
                .getByRole("button", {
                    name: "Verbinden & Vorlage speichern",
                    exact: true,
                })
                .click();
            const data = await untilDone();
            id = data.snapshots[0].id;
            assert.equal(data.snapshots[0].channels, 3);
            await expect(
                page.getByRole("button", {
                    name: "Community fixture",
                    exact: true,
                }),
            ).toBeVisible();
            await page
                .getByRole("button", { name: "Community fixture", exact: true })
                .click();
            await expect(page.locator("[data-tree]")).toContainText(
                "First <unsafe>",
            );
            assert.equal(
                await page.locator("[name=password]").inputValue(),
                "",
            );
        },
    );
    await check(
        "Names descriptions and groups render as text in correct sibling and parent order",
        async () => {
            const top = page.locator("[data-tree] > ul > li > strong");
            assert.deepEqual(await top.allTextContents(), [
                "First <unsafe>",
                "Second",
            ]);
            await expect(page.locator("[data-tree] ul ul")).toContainText(
                "Nested",
            );
            await expect(page.locator("[data-tree] pre")).toContainText(
                "<img src=x onerror=alert(1)>",
            );
            assert.equal(await page.locator("[data-tree] img").count(), 0);
            await expect(page.locator("[data-groups]")).toContainText(
                "Member · 1 lesbare Rechte",
            );
        },
    );
    await check(
        "Snapshot survives plugin disable and enable without storing a source password",
        async () => {
            assert.equal(
                (await request("/api/web/plugins/server-copy/disable", "POST"))
                    .status,
                200,
            );
            assert.equal(
                (await request("/api/plugins/server-copy/status")).status,
                404,
            );
            assert.equal(
                (await request("/api/web/plugins/server-copy/enable", "POST"))
                    .status,
                200,
            );
            const data = (await request("/api/plugins/server-copy/status"))
                .body;
            assert.equal(data.snapshots[0].id, id);
            const saved = await fs.readFile(
                meta.data + "/plugins/server-copy/snapshots/" + id + ".yml",
                "utf8",
            );
            assert.ok(!saved.includes("Private fixture password"));
            await page.reload();
            await expect(
                page.getByRole("button", {
                    name: "Community fixture",
                    exact: true,
                }),
            ).toBeVisible();
            await page
                .getByRole("button", { name: "Community fixture", exact: true })
                .click();
        },
    );
    await check(
        "Dry run writes nothing and confirmation is required for actual import",
        async () => {
            const before = (await request("/api/web/channels")).body;
            await page
                .getByLabel("Zielname", { exact: true })
                .fill("Import QA");
            await page
                .getByRole("button", { name: "Import prüfen", exact: true })
                .click();
            await expect(page.locator("[data-plan-summary]")).toContainText(
                "3 Channels und 2 Gruppen",
            );
            await expect(
                page.getByRole("button", {
                    name: "Kopie jetzt anlegen",
                    exact: true,
                }),
            ).toBeDisabled();
            assert.deepEqual((await request("/api/web/channels")).body, before);
            const denied = await request(
                `/api/plugins/server-copy/snapshots/${id}/apply`,
                "POST",
                {
                    rootName: "Import QA",
                    parentId: 0,
                    copyPermissions: true,
                    confirmation: "wrong",
                },
            );
            assert.equal(denied.status, 400);
        },
    );
    await check(
        "Actual UI import creates remapped channels groups and a durable journal",
        async () => {
            await page
                .getByLabel("Zielnamen zur Bestätigung eingeben", {
                    exact: true,
                })
                .fill("Import QA");
            await page
                .getByRole("button", {
                    name: "Kopie jetzt anlegen",
                    exact: true,
                })
                .click();
            const result = (await untilDone()).job.result;
            assert.equal(result.channels, 3);
            assert.equal(result.groups, 2);
            const channels = (await request("/api/web/channels")).body;
            const rows = Array.isArray(channels) ? channels : channels.channels;
            const get = (name) =>
                rows.find((row) => (row.name ?? row.channel_name) === name);
            assert.ok(get("Import QA"));
            assert.ok(get("Nested"));
            assert.ok(get("Second"));
            const files = await fs.readdir(
                meta.data + "/plugins/server-copy/imports",
            );
            assert.equal(files.length, 1);
            const journal = await fs.readFile(
                meta.data + "/plugins/server-copy/imports/" + files[0],
                "utf8",
            );
            assert.match(journal, /complete: true/);
            assert.match(journal, /server-group/);
            assert.match(journal, /channel-group/);
        },
    );
    await check(
        "A repeated destination name is rejected and read tokens cannot capture or import",
        async () => {
            assert.equal(
                (
                    await request(
                        `/api/plugins/server-copy/snapshots/${id}/plan`,
                        "POST",
                        {
                            rootName: "Import QA",
                            parentId: 0,
                            copyPermissions: true,
                        },
                    )
                ).status,
                400,
            );
            assert.equal(
                (
                    await request(
                        "/api/plugins/server-copy/capture",
                        "POST",
                        { host: "source.invalid", port: 9987, name: "Denied" },
                        meta.read,
                    )
                ).status,
                401,
            );
            assert.equal(
                (
                    await request(
                        `/api/plugins/server-copy/snapshots/${id}/apply`,
                        "POST",
                        {
                            rootName: "Denied",
                            parentId: 0,
                            copyPermissions: true,
                            confirmation: "Denied",
                        },
                        meta.read,
                    )
                ).status,
                401,
            );
        },
    );
    await check(
        "UI fits desktop tablet and mobile in light and dark themes",
        async () => {
            for (const width of [1440, 768, 390, 320]) {
                await page.setViewportSize({ width, height: 1100 });
                for (const theme of ["light", "dark"]) {
                    await page
                        .getByLabel("Farbschema", { exact: true })
                        .selectOption(theme);
                    const overflow = await page.evaluate(
                        () =>
                            document.documentElement.scrollWidth >
                            innerWidth + 1,
                    );
                    assert.equal(overflow, false, `${width} ${theme}`);
                }
            }
            await fs.mkdir("/private/tmp/cerberus-server-copy-shots", {
                recursive: true,
            });
            await page.screenshot({
                path: "/private/tmp/cerberus-server-copy-shots/mobile-dark.png",
                fullPage: true,
            });
        },
    );
    await check(
        "Deleting a saved snapshot leaves imported server objects intact",
        async () => {
            const before = (await request("/api/web/channels")).body;
            assert.equal(
                (
                    await request(
                        `/api/plugins/server-copy/snapshots/${id}`,
                        "DELETE",
                    )
                ).status,
                200,
            );
            assert.equal(
                (await request("/api/plugins/server-copy/status")).body
                    .snapshots.length,
                0,
            );
            assert.deepEqual((await request("/api/web/channels")).body, before);
        },
    );
    assert.deepEqual(errors, []);
    await fs.mkdir("docs", { recursive: true });
    await fs.writeFile(
        "docs/integration-validation.json",
        JSON.stringify(
            {
                mode: "isolated-framework-fixture",
                checks,
                browserErrors: errors,
            },
            null,
            2,
        ) + "\n",
    );
} finally {
    await browser.close();
}
