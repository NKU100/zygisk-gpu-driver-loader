// Discard unused GitHub fields off the UI thread. Keep full notes separate so the
// common parser never scans several megabytes of escaped Markdown a second time.
self.onmessage = ({data}) => {
    try {
        const rows = JSON.parse(new TextDecoder("utf-8", {fatal: true}).decode(data));
        if (!Array.isArray(rows) || rows.length > 50) throw Error("Invalid GitHub release list");
        const notes = [];
        const metadata = rows.map(({id, tag_name, name, draft, published_at, prerelease, body, assets}) => {
            if (!Number.isSafeInteger(id) || !Array.isArray(assets) ||
                (body != null && typeof body !== "string")) throw Error("Invalid GitHub release");
            notes.push(body ?? "");
            return {id, tag_name, name, draft, published_at, prerelease,
                assets: assets.map(({name, size, browser_download_url, download_count, digest}) =>
                    ({name, size, browser_download_url, download_count, digest}))};
        });
        self.postMessage({notes, text: JSON.stringify(metadata)});
    } catch (error) {
        self.postMessage({error: error.message});
    }
};
