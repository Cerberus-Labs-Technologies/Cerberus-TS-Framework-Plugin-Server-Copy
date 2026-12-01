export async function mount(root, api) {
    const abort = new AbortController();
    let selected = null,
        snapshot = null,
        plan = null,
        busy = false,
        previousList = "",
        lastResult = "",
        timer;
    root.innerHTML = `
    <section class="copy-page" aria-label="Serverstruktur kopieren">
      <p class="copy-intro">Ein echter TeamSpeak-Client liest, was er auf der Quelle sehen darf. Speichere die Struktur als Vorlage und lege eine Kopie auf dem Hauptserver an.</p>
      <p role="alert" data-error hidden></p>
      <section class="copy-job" aria-live="polite"><strong data-phase>Bereit</strong><p data-job>Wird geladen …</p><div data-result></div></section>
      <div class="copy-grid">
        <section class="copy-panel"><h3>1 · Quelle aufnehmen</h3>
          <p>Der Client bleibt während der Aufnahme im Eingangs-Channel. Kein ServerQuery-Zugang auf der Quelle nötig.</p>
          <form data-capture><fieldset><div class="copy-fields">
            <label>Server-Host<input name="host" required maxlength="253" placeholder="ts.example.org" autocomplete="off"></label>
            <label>Voice-Port<input name="port" type="number" min="1" max="65535" step="1" value="9987" required></label>
            <label>Server-Passwort<input name="password" type="password" maxlength="128" autocomplete="new-password"><small>Optional. Wird nur für diese Aufnahme verwendet.</small></label>
            <label>Clientname<input name="nickname" value="Cerberus Server Copy" minlength="3" maxlength="30" required></label>
            <label class="copy-wide">Vorlagenname<input name="name" required maxlength="80" placeholder="Community-Server"></label>
          </div><button type="submit">Verbinden & Vorlage speichern</button></fieldset></form>
        </section>
        <section class="copy-panel"><h3>2 · Gespeicherte Vorlagen</h3><p>Vorlagen bleiben nach einem Neustart verfügbar. Beschreibungen werden als Text angezeigt.</p><div data-list></div><p data-empty>Noch keine Vorlage gespeichert.</p></section>
      </div>
      <section class="copy-panel" data-detail hidden><div class="copy-heading"><h3 data-title></h3><div class="copy-actions"><button type="button" data-download>JSON herunterladen</button><button type="button" data-delete>Vorlage löschen</button></div></div>
        <p data-source></p><details open><summary>Channels & Reihenfolge</summary><div data-tree></div></details><details><summary>Server- & Channelgruppen</summary><div data-groups></div></details><div data-warnings></div>
      </section>
      <section class="copy-panel" data-import hidden><h3>3 · Auf diesen Server übertragen</h3><p>Alle Channels landen in einem neuen Bereich. Gruppen bekommen den Zielnamen als Präfix. Es werden keine bestehenden Objekte überschrieben oder gelöscht.</p>
        <form data-target><fieldset><div class="copy-fields"><label>Zielname<input name="rootName" maxlength="25" required placeholder="Serverkopie"></label><label>Parent-Channel-ID<input name="parentId" type="number" min="0" step="1" value="0" required><small>0 = Hauptebene</small></label>
          <label class="copy-check copy-wide"><input name="copyPermissions" type="checkbox" checked>Lesbare Gruppenrechte übernehmen</label></div><button type="submit">Import prüfen</button></fieldset></form>
        <div data-plan hidden><p data-plan-summary></p><div data-plan-warnings></div><label>Zielnamen zur Bestätigung eingeben<input data-confirm autocomplete="off" autocapitalize="none" spellcheck="false"></label><button type="button" data-apply disabled>Kopie jetzt anlegen</button></div>
      </section>
    </section>`;
    const $ = (selector) => root.querySelector(selector);
    const error = (message) => {
        $("[data-error]").hidden = !message;
        $("[data-error]").textContent = message || "";
    };
    const element = (tag, text, cls) => {
        const node = document.createElement(tag);
        if (text !== undefined) node.textContent = text;
        if (cls) node.className = cls;
        return node;
    };
    const request = (path, method = "GET", body) =>
        api.request(path, {
            method,
            ...(body === undefined
                ? {}
                : {
                      body: JSON.stringify(body),
                      headers: { "Content-Type": "application/json" },
                  }),
            signal: abort.signal,
        });
    const run = async (action) => {
        error("");
        try {
            await action();
        } catch (failure) {
            if (!abort.signal.aborted)
                error(failure.message || "Aktion fehlgeschlagen.");
        }
    };
    function warnings(container, values) {
        container.replaceChildren();
        if (!values?.length) return;
        const list = element("ul");
        for (const value of values) list.append(element("li", value));
        container.append(element("h4", "Hinweise"), list);
    }
    function invalidate() {
        plan = null;
        $("[data-plan]").hidden = true;
        $("[data-apply]").disabled = true;
        $("[data-confirm]").value = "";
    }
    function options() {
        const data = new FormData($("[data-target]"));
        return {
            rootName: String(data.get("rootName")).trim(),
            parentId: Number(data.get("parentId")),
            copyPermissions: data.get("copyPermissions") === "on",
        };
    }
    function controls() {
        for (const field of root.querySelectorAll("fieldset"))
            field.disabled = busy;
        $("[data-delete]").disabled = busy;
        $("[data-apply]").disabled =
            busy || !plan || $("[data-confirm]").value !== plan.rootName;
    }
    async function select(id) {
        snapshot = await request("/snapshots/" + encodeURIComponent(id));
        selected = id;
        invalidate();
        $("[data-detail]").hidden = false;
        $("[data-import]").hidden = false;
        $("[data-title]").textContent = snapshot.name;
        $("[data-source]").textContent =
            `${snapshot.source} · ${new Date(snapshot.createdAt).toLocaleString("de-DE")}`;
        $("[data-tree]").replaceChildren();
        const channels = new Map(
            snapshot.channels.map((row) => [Number(row.cid), row]),
        );
        const parent = (row) => Number(row.pid ?? row.cpid ?? 0);
        function tree(parentId, container, depth = 0) {
            if (depth > 30) return;
            const children = [...channels.values()].filter(
                    (row) => parent(row) === parentId,
                ),
                list = element("ul");
            let previous = 0;
            for (let i = 0; i < children.length; i++) {
                const row = children.find(
                    (row) => Number(row.channel_order || 0) === previous,
                );
                if (!row) break;
                const item = element("li"),
                    title = element("strong", row.channel_name);
                item.append(title);
                if (row.channel_topic)
                    item.append(element("p", row.channel_topic, "copy-muted"));
                if (row.channel_description) {
                    const detail = element("details");
                    detail.append(
                        element("summary", "Beschreibung"),
                        element("pre", row.channel_description),
                    );
                    item.append(detail);
                }
                list.append(item);
                tree(Number(row.cid), item, depth + 1);
                previous = Number(row.cid);
            }
            if (children.length) container.append(list);
        }
        tree(0, $("[data-tree]"));
        const groups = $("[data-groups]");
        groups.replaceChildren();
        for (const kind of ["server", "channel"]) {
            groups.append(
                element(
                    "h4",
                    kind === "server" ? "Servergruppen" : "Channelgruppen",
                ),
            );
            const list = element("ul");
            for (const group of snapshot.groups.filter(
                (group) => group.kind === kind,
            ))
                list.append(
                    element(
                        "li",
                        `${group.name} · ${group.permissions.length} lesbare Rechte`,
                    ),
                );
            groups.append(list);
        }
        warnings($("[data-warnings]"), snapshot.warnings);
        controls();
    }
    async function refresh() {
        const data = await request("/status");
        busy = data.busy;
        $("[data-phase]").textContent =
            {
                idle: "Bereit",
                capturing: "Quelle wird gelesen",
                importing: "Kopie wird angelegt",
                done: "Abgeschlossen",
                error: "Fehlgeschlagen",
            }[data.job.phase] || data.job.phase;
        $("[data-job]").textContent = data.job.message;
        const result = data.job.result;
        if (!result && lastResult) {
            lastResult = "";
            $("[data-result]").replaceChildren();
        }
        if (result && JSON.stringify(result) !== lastResult) {
            lastResult = JSON.stringify(result);
            const box = $("[data-result]");
            box.replaceChildren();
            if (result.rootId)
                box.append(
                    element(
                        "p",
                        `Kopie in Channel ${result.rootId} angelegt: ${result.channels} Channels, ${result.groups} Gruppen.`,
                    ),
                );
            warnings(box.appendChild(element("div")), result.warnings);
        }
        const next = JSON.stringify(data.snapshots);
        if (next !== previousList) {
            previousList = next;
            const list = $("[data-list]");
            list.replaceChildren();
            $("[data-empty]").hidden = data.snapshots.length > 0;
            for (const saved of data.snapshots) {
                const card = element("article", undefined, "copy-snapshot"),
                    button = element("button", saved.name);
                button.type = "button";
                button.addEventListener(
                    "click",
                    () => run(() => select(saved.id)),
                    { signal: abort.signal },
                );
                card.append(
                    button,
                    element(
                        "p",
                        `${saved.channels} Channels · ${saved.serverGroups} Servergruppen · ${saved.channelGroups} Channelgruppen`,
                    ),
                    element(
                        "small",
                        new Date(saved.createdAt).toLocaleString("de-DE"),
                    ),
                );
                list.append(card);
            }
        }
        controls();
    }
    $("[data-capture]").addEventListener(
        "submit",
        (event) => {
            event.preventDefault();
            run(async () => {
                const data = Object.fromEntries(
                    new FormData(event.currentTarget),
                );
                data.port = Number(data.port);
                try {
                    await request("/capture", "POST", data);
                    await refresh();
                } finally {
                    $("[name=password]").value = "";
                }
            });
        },
        { signal: abort.signal },
    );
    $("[data-target]").addEventListener("input", invalidate, {
        signal: abort.signal,
    });
    $("[data-target]").addEventListener(
        "submit",
        (event) => {
            event.preventDefault();
            run(async () => {
                invalidate();
                plan = await request(
                    `/snapshots/${selected}/plan`,
                    "POST",
                    options(),
                );
                $("[data-plan]").hidden = false;
                $("[data-plan-summary]").textContent =
                    `Neuer Bereich „${plan.rootName}“: ${plan.channels} Channels und ${plan.groups} Gruppen.`;
                warnings($("[data-plan-warnings]"), plan.warnings);
                controls();
            });
        },
        { signal: abort.signal },
    );
    $("[data-confirm]").addEventListener("input", controls, {
        signal: abort.signal,
    });
    $("[data-apply]").addEventListener(
        "click",
        () =>
            run(async () => {
                await request(`/snapshots/${selected}/apply`, "POST", {
                    ...options(),
                    confirmation: $("[data-confirm]").value,
                });
                invalidate();
                await refresh();
            }),
        { signal: abort.signal },
    );
    $("[data-download]").addEventListener(
        "click",
        () => {
            if (!snapshot) return;
            const url = URL.createObjectURL(
                new Blob([JSON.stringify(snapshot, null, 2)], {
                    type: "application/json",
                }),
            );
            const link = element("a");
            link.href = url;
            link.download = `server-copy-${selected}.json`;
            link.click();
            setTimeout(() => URL.revokeObjectURL(url), 1000);
        },
        { signal: abort.signal },
    );
    $("[data-delete]").addEventListener(
        "click",
        () =>
            run(async () => {
                if (
                    !confirm(
                        "Diese gespeicherte Vorlage löschen? Bereits angelegte Channels und Gruppen bleiben erhalten.",
                    )
                )
                    return;
                await request(`/snapshots/${selected}`, "DELETE");
                selected = null;
                snapshot = null;
                invalidate();
                $("[data-detail]").hidden = true;
                $("[data-import]").hidden = true;
                await refresh();
            }),
        { signal: abort.signal },
    );
    await run(refresh);
    const poll = async () => {
        if (abort.signal.aborted) return;
        await run(refresh);
        if (!abort.signal.aborted) timer = setTimeout(poll, 2500);
    };
    timer = setTimeout(poll, 2500);
    return () => {
        abort.abort();
        clearTimeout(timer);
    };
}
