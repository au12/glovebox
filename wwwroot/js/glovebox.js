/* ==========================================================================
   Glovebox client: shell navigation, sheets, quick actions, markdown,
   the attachment viewer and small conveniences. Loaded on every page.
   ========================================================================== */

/* ---------- colour mode ---------- */
function gbApplyColorMode() {
    var root = document.documentElement;
    var mode = root.getAttribute('data-gb-color-mode');
    if (mode === 'system') {
        root.setAttribute('data-bs-theme', window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light');
    }
}
(function () {
    try {
        window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', gbApplyColorMode);
    } catch (e) { }
})();

/* ---------- count labels ("12 records") ---------- */
function gbSetCountLabel(label, count) {
    var $label = $(label);
    if ($label.length == 0 || $label.attr('data-many') === undefined) {
        return false;
    }
    var noun = count == 1 ? $label.attr('data-one') : $label.attr('data-many');
    $label.text(`${Number(count).toLocaleString()} ${noun}`);
    return true;
}

/* ---------- charts ---------- */
function gbCssVar(name) {
    try {
        return getComputedStyle(document.documentElement).getPropertyValue(name).trim();
    } catch (e) {
        return '';
    }
}
function gbIsDark() {
    return document.documentElement.getAttribute('data-bs-theme') === 'dark';
}
function gbChartInk() {
    return gbCssVar('--gb-text-2') || (gbIsDark() ? '#fff' : '#000');
}
function gbChartPaper() {
    return gbCssVar('--gb-surface') || (gbIsDark() ? '#000' : '#fff');
}
function gbChartBar() {
    return gbIsDark() ? 'rgba(236, 233, 226, .46)' : 'rgba(24, 24, 22, .72)';
}
function gbChartDefaults() {
    if (!window.Chart || !Chart.defaults) {
        return;
    }
    try {
        Chart.defaults.font.family = getComputedStyle(document.body).fontFamily;
        Chart.defaults.font.size = 12;
        Chart.defaults.color = gbChartInk();
        Chart.defaults.borderColor = gbCssVar('--gb-line') || 'rgba(128,128,128,.2)';
        Chart.defaults.plugins.legend.labels.usePointStyle = true;
        Chart.defaults.plugins.legend.labels.boxWidth = 8;
        Chart.defaults.plugins.tooltip.backgroundColor = gbCssVar('--gb-ink') || '#111';
        Chart.defaults.plugins.tooltip.titleColor = gbCssVar('--gb-on-ink') || '#fff';
        Chart.defaults.plugins.tooltip.bodyColor = gbCssVar('--gb-on-ink') || '#fff';
        Chart.defaults.plugins.tooltip.cornerRadius = 10;
        Chart.defaults.plugins.tooltip.padding = 10;
    } catch (e) { }
}
$(gbChartDefaults);

/* ---------- markdown (replaces drawdown; sanitised) ---------- */
function gbRenderMarkdown(text) {
    if (text == undefined || text == null) {
        return '';
    }
    var html = '';
    try {
        if (window.marked) {
            html = window.marked.parse(String(text), { gfm: true, breaks: true });
        } else {
            html = $('<div>').text(text).html().replace(/\n/g, '<br>');
        }
    } catch (e) {
        html = $('<div>').text(text).html().replace(/\n/g, '<br>');
    }
    if (window.DOMPurify) {
        html = window.DOMPurify.sanitize(html, { ADD_ATTR: ['target'] });
    }
    return html;
}
//kept for existing callers (stickers, kiosk, markdown overlays)
function markdown(text) {
    return gbRenderMarkdown(text);
}
function gbHydrateMarkdown(scope) {
    $(scope || document).find('[data-gb-markdown-source]').each(function () {
        var source = $(this);
        var target = $(source.attr('data-gb-markdown-source'));
        if (target.length) {
            target.html(gbRenderMarkdown(source.val ? source.val() : source.text()));
            target.find('a[href]').attr('target', '_blank').attr('rel', 'noopener');
        }
    });
}

/* ---------- tab proxies (bottom nav, sheets, quick links) ---------- */
function gbShowTab(tabId) {
    var elem = document.getElementById(tabId);
    if (!elem) {
        return false;
    }
    if (elem.classList.contains('d-none')) {
        return false;
    }
    bootstrap.Tab.getOrCreateInstance(elem).show();
    gbCloseSheets();
    window.scrollTo({ top: 0, behavior: 'auto' });
    return true;
}
function gbSyncTabProxies(activeId) {
    $('[data-gb-tab]').each(function () {
        $(this).toggleClass('active', $(this).attr('data-gb-tab') === activeId);
    });
    //"More" lights up when the active section only lives in the more sheet
    var moreButton = $('[data-gb-more]');
    if (moreButton.length) {
        var visibleInBar = $('.gb-bottomnav [data-gb-tab="' + activeId + '"]').length > 0;
        moreButton.toggleClass('active', !visibleInBar && activeId != undefined);
    }
}
function gbBindTabProxies() {
    $(document).on('click', '[data-gb-tab]', function (e) {
        e.preventDefault();
        gbShowTab($(this).attr('data-gb-tab'));
    });
    $(document).on('shown.bs.tab', 'button[data-bs-toggle="tab"]', function (e) {
        gbSyncTabProxies(e.target.id);
        var label = $(e.target).attr('data-gb-title') || $(e.target).text().trim();
        var head = $('#gbSectionTitle');
        if (head.length) {
            head.text(label);
            $('#gbSectionHead').toggleClass('d-none', e.target.id === 'report-tab');
        }
    });
}

/* ---------- sheets ---------- */
function gbOpenSheet(id) {
    gbCloseSheets();
    var sheet = $('#' + id);
    if (!sheet.length) {
        return;
    }
    sheet.addClass('open').attr('aria-hidden', 'false');
    $('.gb-sheet-backdrop').addClass('open');
    setTimeout(function () { sheet.find('button, a').first().trigger('focus'); }, 50);
}
function gbCloseSheets() {
    $('.gb-sheet.open').removeClass('open').attr('aria-hidden', 'true');
    $('.gb-sheet-backdrop').removeClass('open');
}
$(document).on('click', '.gb-sheet-backdrop', gbCloseSheets);
$(document).on('keydown', function (e) {
    if (e.key === 'Escape' && $('.gb-sheet.open').length) {
        gbCloseSheets();
    }
});

/* ---------- vehicle page helpers ---------- */
var gbAddFunctions = {
    'servicerecord': function () { return typeof showAddServiceRecordModal === 'function' && showAddServiceRecordModal(); },
    'accident': function () { return typeof showAddCollisionRecordModal === 'function' && showAddCollisionRecordModal(); },
    'upgrade': function () { return typeof showAddUpgradeRecordModal === 'function' && showAddUpgradeRecordModal(); },
    'gas': function () { return typeof showAddGasRecordModal === 'function' && showAddGasRecordModal(); },
    'odometer': function () { return typeof showAddOdometerRecordModal === 'function' && showAddOdometerRecordModal(); },
    'notes': function () { return typeof showAddNoteModal === 'function' && showAddNoteModal(); },
    'tax': function () { return typeof showAddTaxRecordModal === 'function' && showAddTaxRecordModal(); },
    'plan': function () { return typeof showAddPlanRecordModal === 'function' && showAddPlanRecordModal(); },
    'supply': function () { return typeof showAddSupplyRecordModal === 'function' && showAddSupplyRecordModal(); },
    'equipment': function () { return typeof showAddEquipmentRecordModal === 'function' && showAddEquipmentRecordModal(); },
    'inspection': function () { return typeof useInspectionRecordTemplate === 'function' && useInspectionRecordTemplate(); }
};
var gbModalContentIds = {
    'servicerecord': '#serviceRecordModalContent',
    'accident': '#collisionRecordModalContent',
    'upgrade': '#upgradeRecordModalContent',
    'gas': '#gasRecordModalContent',
    'odometer': '#odometerRecordModalContent',
    'notes': '#noteModalContent',
    'tax': '#taxRecordModalContent',
    'plan': '#planRecordModalContent',
    'supply': '#supplyRecordModalContent',
    'equipment': '#equipmentRecordModalContent',
    'inspection': '#inspectionRecordModalContent'
};
function gbCurrentTab() {
    var active = $('#vehicleTab button.active[data-bs-toggle="tab"]');
    return active.length ? active.attr('id').replace('-tab', '') : '';
}
//Open the "add" form of any section, switching to that section first.
function gbQuickAdd(tab) {
    gbCloseSheets();
    if (tab === 'reminder') {
        showAddReminderModal();
        return;
    }
    if (gbCurrentTab() === tab && gbAddFunctions[tab]) {
        gbAddFunctions[tab]();
        return;
    }
    setBrowserHistory('add', '1');
    if (!gbShowTab(tab + '-tab')) {
        setBrowserHistory('add', '');
        errorToast('That section is turned off in Settings');
    }
}
//Open an existing record in its section.
function gbOpenRecord(tab, recordId) {
    gbCloseSheets();
    if (gbCurrentTab() === tab) {
        var editFunctions = {
            'servicerecord': 'showEditServiceRecordModal', 'accident': 'showEditCollisionRecordModal', 'upgrade': 'showEditUpgradeRecordModal',
            'gas': 'showEditGasRecordModal', 'odometer': 'showEditOdometerRecordModal', 'notes': 'showNoteViewer', 'tax': 'showEditTaxRecordModal',
            'plan': 'showEditPlanRecordModal', 'supply': 'showEditSupplyRecordModal', 'equipment': 'showEditEquipmentRecordModal',
            'inspection': 'showEditInspectionRecordModal', 'reminder': 'showEditReminderRecordModal'
        };
        var fn = window[editFunctions[tab]];
        if (typeof fn === 'function') {
            fn(recordId);
        }
        return;
    }
    setBrowserHistory('id', recordId);
    if (!gbShowTab(tab + '-tab')) {
        setBrowserHistory('id', '');
    }
}
//Log a service record that completes (and rolls forward) a recurring reminder.
function gbLogReminder(reminderId, description, isRecurring) {
    gbCloseSheets();
    var target = 'servicerecord';
    if ($('#servicerecord-tab').length == 0 || $('#servicerecord-tab').hasClass('d-none')) {
        if (isRecurring) {
            gbMarkReminderDone(reminderId);
        } else {
            showEditReminderRecordModal(reminderId);
        }
        return;
    }
    var apply = function () {
        $('#serviceRecordDescription').val(description).trigger('change');
        if (isRecurring) {
            recurringReminderRecordId = [reminderId];
            if ($('.gb-linked-reminder').length == 0) {
                $('#serviceRecordDescription').after(`<div class="gb-callout mt-2 gb-linked-reminder"><i class="bi bi-arrow-repeat"></i><span>Saving this record rolls the reminder forward to its next interval.</span></div>`);
            }
        }
    };
    var openWhenReady = function () {
        waitForElement('#serviceRecordDescription', apply, '');
    };
    //drop any previously loaded form so the prefill lands on the fresh one
    $('#serviceRecordModalContent').html('');
    if (gbCurrentTab() === target) {
        showAddServiceRecordModal();
        openWhenReady();
        return;
    }
    setBrowserHistory('add', '1');
    gbShowTab(target + '-tab');
    openWhenReady();
}
function gbMarkReminderDone(reminderId) {
    $.post(`/Vehicle/PushbackRecurringReminderRecord?reminderRecordId=${reminderId}`, function (data) {
        if (data.success) {
            successToast("Reminder rolled forward");
            gbRefreshActiveTab();
        } else {
            errorToast(data.message);
        }
    });
}
function gbRefreshActiveTab() {
    if (typeof GetVehicleId !== 'function') {
        return;
    }
    var vehicleId = GetVehicleId().vehicleId;
    switch (gbCurrentTab()) {
        case 'report': getVehicleReport(vehicleId); break;
        case 'reminder': getVehicleReminders(vehicleId); break;
        default: getVehicleHaveImportantReminders(vehicleId); break;
    }
}
//When a record is changed from the overview, refresh the overview instead of the (hidden) section list.
function gbRefreshAfterChange() {
    if (typeof GetVehicleId === 'function' && gbCurrentTab() === 'report') {
        getVehicleReport(GetVehicleId().vehicleId);
        return true;
    }
    return false;
}
function gbTogglePin(noteId) {
    $.post('/Vehicle/PinNotes', { noteIds: [noteId], isToggle: true, pinStatus: false }, function (data) {
        if (data.success) {
            $('#noteViewerModal').modal('hide');
            successToast('Note updated');
            if (!gbRefreshAfterChange()) {
                getVehicleNotes(GetVehicleId().vehicleId);
            }
        } else {
            errorToast(data.message);
        }
    });
}
function gbLoadVehicleSwitcher(vehicleId) {
    var menu = $('#gbSwitcherMenu');
    if (menu.attr('data-loaded') === 'true') {
        return;
    }
    $.get(`/Vehicle/GetVehicleSwitcher?vehicleId=${vehicleId}`, function (data) {
        menu.html(data).attr('data-loaded', 'true');
    });
}

/* ---------- notes ---------- */
function showNoteViewer(noteId) {
    $.get(`/Vehicle/GetNoteForViewById?noteId=${noteId}`, function (data) {
        if (data) {
            $('#noteViewerModalContent').html(data);
            gbHydrateMarkdown('#noteViewerModalContent');
            gbHydrateFileThumbs('#noteViewerModalContent');
            $('#noteViewerModal').modal('show');
        }
    }).fail(function () {
        errorToast(genericErrorMessage());
    });
}
function gbEditNoteFromViewer(noteId) {
    $('#noteViewerModal').one('hidden.bs.modal', function () {
        showEditNoteModal(noteId, true);
    }).modal('hide');
}

/* ---------- attachments ---------- */
var gbViewer = { items: [], index: 0, pdf: null, zoom: 1, renderToken: 0 };
function gbFileKind(location) {
    if (location == undefined) {
        return 'other';
    }
    var loc = String(location);
    if (loc.startsWith('::')) {
        return 'record';
    }
    var isLocal = loc.startsWith('/documents') || loc.startsWith('documents') || loc.startsWith('/temp') || loc.startsWith('temp') || loc.startsWith('/images');
    if (!isLocal) {
        return 'link';
    }
    var ext = loc.split('?')[0].split('.').pop().toLowerCase();
    if (['png', 'jpg', 'jpeg', 'gif', 'webp', 'bmp', 'avif', 'svg', 'heic', 'heif'].includes(ext)) return ext === 'heic' || ext === 'heif' ? 'other' : 'image';
    if (ext === 'pdf') return 'pdf';
    if (['mp4', 'webm', 'mov', 'm4v', 'ogv'].includes(ext)) return 'video';
    if (['mp3', 'm4a', 'wav', 'ogg', 'oga', 'aac', 'flac'].includes(ext)) return 'audio';
    if (['md', 'markdown'].includes(ext)) return 'markdown';
    if (ext === 'csv' || ext === 'tsv') return 'csv';
    if (['txt', 'log', 'json', 'xml', 'yml', 'yaml', 'ini', 'cfg', 'conf', 'gpx', 'kml', 'html', 'htm'].includes(ext)) return 'text';
    return 'other';
}
function gbFileIcon(kind, location) {
    var ext = String(location || '').split('?')[0].split('.').pop().toLowerCase();
    switch (kind) {
        case 'image': return 'bi-file-earmark-image';
        case 'pdf': return 'bi-file-earmark-pdf';
        case 'video': return 'bi-file-earmark-play';
        case 'audio': return 'bi-file-earmark-music';
        case 'markdown': case 'text': return 'bi-file-earmark-text';
        case 'csv': return 'bi-file-earmark-spreadsheet';
        case 'link': return 'bi-link-45deg';
        case 'record': return 'bi-box-arrow-in-up-right';
    }
    if (['xls', 'xlsx', 'xlsm', 'ods'].includes(ext)) return 'bi-file-earmark-spreadsheet';
    if (['doc', 'docx', 'odt', 'rtf'].includes(ext)) return 'bi-file-earmark-word';
    if (['zip', '7z', 'rar', 'gz', 'tar'].includes(ext)) return 'bi-file-earmark-zip';
    return 'bi-file-earmark';
}
function gbDownloadName(name, location) {
    var ext = String(location || '').split('?')[0].split('.').pop();
    if (!name) return 'attachment.' + ext;
    return name.toLowerCase().endsWith('.' + ext.toLowerCase()) ? name : name + '.' + ext;
}
//Collect the sibling attachments of an element so the viewer can page through them.
function gbCollectGallery(elem) {
    var container = $(elem).closest('[data-gb-gallery]');
    if (!container.length) {
        return null;
    }
    var items = [];
    container.find('[data-gb-file]').each(function () {
        items.push({ name: $(this).attr('data-name'), location: $(this).attr('data-location') });
    });
    return items;
}
$(document).on('click', '[data-gb-file] .gb-file-preview, [data-gb-file].gb-file-open, [data-gb-file] .gb-file-name', function (e) {
    e.preventDefault();
    e.stopPropagation();
    var file = $(this).closest('[data-gb-file]');
    var gallery = gbCollectGallery(file) || [{ name: file.attr('data-name'), location: file.attr('data-location') }];
    var index = gallery.findIndex(x => x.location == file.attr('data-location'));
    gbOpenViewer(gallery, Math.max(0, index));
});
//Kept name: called from many places with (fileName, fileLocation).
function openAttachmentPreview(fileName, fileLocation, gallery, index) {
    if (gallery && gallery.length) {
        gbOpenViewer(gallery, index || 0);
    } else {
        gbOpenViewer([{ name: fileName, location: fileLocation }], 0);
    }
}
function closeAttachmentPreview() {
    $('#attachmentPreviewModal').modal('hide');
}
function gbOpenViewer(items, index) {
    gbViewer.items = items;
    gbViewer.index = index;
    var content = $('#attachmentPreviewModalContent');
    content.html(`
        <div class="gb-viewer">
            <div class="gb-viewer-bar">
                <button type="button" class="btn btn-ghost btn-icon" onclick="closeAttachmentPreview()" aria-label="Close"><i class="bi bi-x-lg"></i></button>
                <div class="gb-viewer-title"><i class="bi gb-viewer-kind"></i><strong></strong><small class="gb-viewer-count"></small></div>
                <div class="d-flex gap-1 gb-viewer-tools"></div>
            </div>
            <div class="gb-viewer-stage"></div>
        </div>`);
    var modal = $('#attachmentPreviewModal');
    modal.off('hidden.bs.modal.gbviewer').on('hidden.bs.modal.gbviewer', function () {
        gbViewer.renderToken++;
        if (gbViewer.pdf) { try { gbViewer.pdf.destroy(); } catch (e) { } gbViewer.pdf = null; }
        content.html('');
    });
    modal.modal('show');
    gbRenderViewerItem();
}
function gbViewerStep(delta) {
    if (gbViewer.items.length < 2) return;
    gbViewer.index = (gbViewer.index + delta + gbViewer.items.length) % gbViewer.items.length;
    gbRenderViewerItem();
}
$(document).on('keydown', function (e) {
    if (!$('#attachmentPreviewModal').hasClass('show')) return;
    if (e.key === 'ArrowRight') gbViewerStep(1);
    if (e.key === 'ArrowLeft') gbViewerStep(-1);
});
function gbRenderViewerItem() {
    var item = gbViewer.items[gbViewer.index];
    var kind = gbFileKind(item.location);
    var token = ++gbViewer.renderToken;
    if (gbViewer.pdf) { try { gbViewer.pdf.destroy(); } catch (e) { } gbViewer.pdf = null; }
    gbViewer.zoom = 1;
    var root = $('#attachmentPreviewModalContent');
    root.find('.gb-viewer-title strong').text(item.name || 'Attachment');
    root.find('.gb-viewer-kind').attr('class', 'bi gb-viewer-kind ' + gbFileIcon(kind, item.location));
    root.find('.gb-viewer-count').text(gbViewer.items.length > 1 ? `${gbViewer.index + 1} of ${gbViewer.items.length}` : '');
    var tools = root.find('.gb-viewer-tools').empty();
    var stage = root.find('.gb-viewer-stage').removeClass('zoomed').empty();
    if (kind === 'pdf') {
        tools.append(`<button type="button" class="btn btn-ghost btn-icon" onclick="gbPdfZoom(-0.25)" aria-label="Zoom out"><i class="bi bi-zoom-out"></i></button>`);
        tools.append(`<button type="button" class="btn btn-ghost btn-icon" onclick="gbPdfZoom(0.25)" aria-label="Zoom in"><i class="bi bi-zoom-in"></i></button>`);
    }
    if (kind !== 'record') {
        tools.append($('<a class="btn btn-ghost btn-icon" target="_blank" rel="noopener" aria-label="Open in new tab" title="Open in new tab"><i class="bi bi-box-arrow-up-right"></i></a>').attr('href', item.location));
    }
    if (kind !== 'link' && kind !== 'record') {
        tools.append($('<a class="btn btn-ghost btn-icon" aria-label="Download" title="Download"><i class="bi bi-download"></i></a>').attr('href', item.location).attr('download', gbDownloadName(item.name, item.location)));
    }
    if (kind !== 'record' && !String(item.location).startsWith('/temp')) {
        tools.append(`<button type="button" class="btn btn-ghost btn-icon gb-hide-sm" aria-label="Copy link" title="Copy link" onclick="gbCopyAttachmentLink()"><i class="bi bi-link-45deg"></i></button>`);
    }
    if (gbViewer.items.length > 1) {
        stage.append(`<button type="button" class="gb-viewer-nav prev" onclick="gbViewerStep(-1)" aria-label="Previous"><i class="bi bi-chevron-left"></i></button>`);
        stage.append(`<button type="button" class="gb-viewer-nav next" onclick="gbViewerStep(1)" aria-label="Next"><i class="bi bi-chevron-right"></i></button>`);
    }
    switch (kind) {
        case 'image':
            var img = $('<img alt="">').attr('src', item.location);
            img.on('click', function (e) {
                e.stopPropagation();
                stage.toggleClass('zoomed');
            });
            stage.append(img);
            break;
        case 'pdf':
            var pdfContainer = $('<div class="gb-viewer-pdf"><div class="gb-spinner"></div></div>');
            stage.append(pdfContainer);
            gbRenderPdf(item.location, pdfContainer, token);
            break;
        case 'video':
            stage.append($('<video controls playsinline preload="metadata"></video>').attr('src', item.location));
            break;
        case 'audio':
            stage.append($('<audio controls preload="metadata"></audio>').attr('src', item.location));
            break;
        case 'markdown':
        case 'text':
        case 'csv':
            var textContainer = $('<div class="gb-viewer-text"><div class="gb-spinner mx-auto"></div></div>');
            stage.append(textContainer);
            fetch(item.location, { credentials: 'same-origin' }).then(r => r.text()).then(text => {
                if (token !== gbViewer.renderToken) return;
                textContainer.empty();
                if (kind === 'markdown') {
                    textContainer.append($('<div class="gb-markdown"></div>').html(gbRenderMarkdown(text)));
                } else if (kind === 'csv') {
                    textContainer.append(gbCsvTable(text, item.location.toLowerCase().endsWith('.tsv') ? '\t' : ','));
                } else {
                    textContainer.append($('<pre></pre>').text(text));
                }
            }).catch(() => textContainer.html(gbViewerFallbackCard(item, kind)));
            break;
        case 'link':
            stage.append(`<div class="gb-viewer-card"><i class="bi bi-link-45deg gb-viewer-icon"></i><h3></h3><p class="text-break gb-link-text"></p><div class="d-flex gap-2 justify-content-center flex-wrap"><a class="btn btn-primary" target="_blank" rel="noopener"><i class="bi bi-box-arrow-up-right"></i>Open link</a><button type="button" class="btn btn-secondary" onclick="gbCopyAttachmentLink()"><i class="bi bi-clipboard"></i>Copy link</button></div></div>`);
            stage.find('h3').text(item.name);
            stage.find('.gb-link-text').text(item.location);
            stage.find('a.btn-primary').attr('href', item.location);
            break;
        case 'record':
            var parts = String(item.location).split(':');
            stage.append(`<div class="gb-viewer-card"><i class="bi bi-box-arrow-in-up-right gb-viewer-icon"></i><h3></h3><p>This attachment points to another record.</p><button type="button" class="btn btn-primary"><i class="bi bi-arrow-right"></i>Go to record</button></div>`);
            stage.find('h3').text(item.name);
            stage.find('button.btn-primary').on('click', function () {
                if (typeof loadRecordAttachment === 'function') {
                    loadRecordAttachment(parts[3], parts[2]);
                }
            });
            break;
        default:
            stage.append(gbViewerFallbackCard(item, kind));
            break;
    }
    //swipe between attachments on touch screens
    var startX = null;
    stage.off('touchstart.gb touchend.gb').on('touchstart.gb', function (e) {
        if (e.originalEvent.touches.length === 1 && !stage.hasClass('zoomed') && kind !== 'pdf') {
            startX = e.originalEvent.touches[0].clientX;
        } else {
            startX = null;
        }
    }).on('touchend.gb', function (e) {
        if (startX === null) return;
        var dx = e.originalEvent.changedTouches[0].clientX - startX;
        if (Math.abs(dx) > 60) gbViewerStep(dx < 0 ? 1 : -1);
        startX = null;
    });
}
function gbViewerFallbackCard(item, kind) {
    var card = $(`<div class="gb-viewer-card"><i class="bi ${gbFileIcon(kind, item.location)} gb-viewer-icon"></i><h3></h3><p>This file type can't be previewed in the browser.</p><div class="d-flex gap-2 justify-content-center flex-wrap"><a class="btn btn-primary"><i class="bi bi-download"></i>Download</a><a class="btn btn-secondary" target="_blank" rel="noopener"><i class="bi bi-box-arrow-up-right"></i>Open in new tab</a></div></div>`);
    card.find('h3').text(item.name);
    card.find('a.btn-primary').attr('href', item.location).attr('download', gbDownloadName(item.name, item.location));
    card.find('a.btn-secondary').attr('href', item.location);
    return card;
}
function gbCsvTable(text, delimiter) {
    var rows = text.split(/\r?\n/).filter(x => x.trim() != '').slice(0, 500).map(line => {
        var cells = [];
        var current = '';
        var quoted = false;
        for (var i = 0; i < line.length; i++) {
            var ch = line[i];
            if (ch === '"') {
                if (quoted && line[i + 1] === '"') { current += '"'; i++; }
                else quoted = !quoted;
            } else if (ch === delimiter && !quoted) {
                cells.push(current); current = '';
            } else {
                current += ch;
            }
        }
        cells.push(current);
        return cells;
    });
    var table = $('<table class="gb-csv"></table>');
    rows.forEach((row, index) => {
        var tr = $('<tr></tr>');
        row.forEach(cell => tr.append($(index === 0 ? '<th></th>' : '<td></td>').text(cell)));
        table.append(tr);
    });
    return table;
}
function gbCopyAttachmentLink() {
    var item = gbViewer.items[gbViewer.index];
    if (!item) return;
    var link = item.location.startsWith('/') ? window.location.origin + item.location : item.location;
    if (navigator.clipboard) {
        navigator.clipboard.writeText(link).then(() => successToast('Link copied'));
    }
}
var gbPdfLib = null;
function gbLoadPdfLib() {
    if (gbPdfLib) {
        return Promise.resolve(gbPdfLib);
    }
    return import('/lib/pdfjs/pdf.min.mjs').then(lib => {
        lib.GlobalWorkerOptions.workerSrc = '/lib/pdfjs/pdf.worker.min.mjs';
        gbPdfLib = lib;
        return lib;
    });
}
function gbRenderPdf(location, container, token) {
    gbLoadPdfLib().then(lib => {
        var task = lib.getDocument({
            url: location,
            cMapUrl: '/lib/pdfjs/cmaps/',
            cMapPacked: true,
            standardFontDataUrl: '/lib/pdfjs/standard_fonts/',
            wasmUrl: '/lib/pdfjs/wasm/',
            withCredentials: true
        });
        return task.promise;
    }).then(pdf => {
        if (token !== gbViewer.renderToken) {
            pdf.destroy();
            return;
        }
        gbViewer.pdf = pdf;
        $('#attachmentPreviewModalContent .gb-viewer-count').text(`${pdf.numPages} page${pdf.numPages == 1 ? '' : 's'}`);
        gbDrawPdfPages(container, token);
    }).catch(err => {
        console.warn('Glovebox: falling back to the browser PDF viewer', err);
        if (token !== gbViewer.renderToken) return;
        container.replaceWith($('<iframe title="PDF"></iframe>').attr('src', location));
    });
}
function gbDrawPdfPages(container, token) {
    var pdf = gbViewer.pdf;
    if (!pdf) return;
    container.empty();
    var available = Math.max(280, Math.min(container.width() || window.innerWidth, 1100) - 32);
    var ratio = window.devicePixelRatio || 1;
    var pages = [];
    for (var i = 1; i <= pdf.numPages; i++) {
        var holder = $(`<div class="gb-pdf-page"><canvas></canvas><span class="gb-pdf-page-num">${i}</span></div>`);
        container.append(holder);
        pages.push(holder);
    }
    var renderPage = function (pageNumber) {
        if (token !== gbViewer.renderToken || pageNumber > pdf.numPages) return;
        pdf.getPage(pageNumber).then(page => {
            var base = page.getViewport({ scale: 1 });
            var scale = (available / base.width) * gbViewer.zoom;
            var viewport = page.getViewport({ scale: scale * ratio });
            var canvas = pages[pageNumber - 1].find('canvas')[0];
            canvas.width = viewport.width;
            canvas.height = viewport.height;
            canvas.style.width = (viewport.width / ratio) + 'px';
            canvas.style.height = (viewport.height / ratio) + 'px';
            return page.render({ canvasContext: canvas.getContext('2d'), viewport: viewport, canvas: canvas }).promise;
        }).then(() => renderPage(pageNumber + 1)).catch(err => console.warn(err));
    };
    renderPage(1);
}
function gbPdfZoom(delta) {
    gbViewer.zoom = Math.min(3, Math.max(0.5, gbViewer.zoom + delta));
    var container = $('#attachmentPreviewModalContent .gb-viewer-pdf');
    if (container.length) {
        gbDrawPdfPages(container, gbViewer.renderToken);
    }
}
//Render a first-page thumbnail for PDFs in attachment grids.
function gbHydrateFileThumbs(scope) {
    $(scope || document).find('[data-gb-file][data-kind="pdf"] .gb-file-preview:not([data-thumb])').each(function () {
        var preview = $(this).attr('data-thumb', '1');
        var location = preview.closest('[data-gb-file]').attr('data-location');
        gbLoadPdfLib().then(lib => lib.getDocument({ url: location, withCredentials: true, cMapUrl: '/lib/pdfjs/cmaps/', cMapPacked: true, standardFontDataUrl: '/lib/pdfjs/standard_fonts/', wasmUrl: '/lib/pdfjs/wasm/' }).promise)
            .then(pdf => pdf.getPage(1).then(page => {
                var base = page.getViewport({ scale: 1 });
                var width = preview.width() || 160;
                var scale = (width * 2) / base.width;
                var viewport = page.getViewport({ scale: scale });
                var canvas = document.createElement('canvas');
                canvas.width = viewport.width;
                canvas.height = viewport.height;
                return page.render({ canvasContext: canvas.getContext('2d'), viewport: viewport, canvas: canvas }).promise.then(() => {
                    var img = $('<img alt="">').attr('src', canvas.toDataURL('image/jpeg', 0.8)).css('object-position', 'top');
                    preview.empty().append(img);
                    pdf.destroy();
                });
            }))
            .catch(() => { });
    });
}

$(document).on('shown.bs.modal', '.modal', function () {
    gbHydrateFileThumbs(this);
});

/* ---------- cost hiding ---------- */
//With costs hidden, required cost inputs get a 0 so records can still be saved.
$(document).on('show.bs.modal', '.modal', function () {
    if (typeof getGlobalConfig !== 'function' || !getGlobalConfig().hideCosts) {
        return;
    }
    var modal = $(this);
    setTimeout(function () {
        modal.find('input[id$="RecordCost"]').each(function () {
            if ($(this).val().trim() === '') {
                $(this).val('0');
            }
        });
    }, 0);
});

/* ---------- save feedback ---------- */
var gbSavebarTimer = null;
function gbShowSaved(message) {
    var bar = $('#gbSavebar');
    bar.find('span').text(message || 'Saved');
    bar.addClass('show');
    clearTimeout(gbSavebarTimer);
    gbSavebarTimer = setTimeout(function () { bar.removeClass('show'); }, 1800);
}

/* A database that can't be read answers 503 with X-Glovebox-Error. Parts of a page are loaded one
   by one, so say it once instead of leaving empty tabs that look like "no records". */
(function () {
    var lastShown = 0;
    $(document).ajaxError(function (event, xhr) {
        if (!xhr || xhr.status !== 503 || xhr.getResponseHeader("X-Glovebox-Error") !== "database") { return; }
        var now = Date.now();
        if (now - lastShown < 8000) { return; }
        lastShown = now;
        var message = (xhr.responseJSON && xhr.responseJSON.message) || "The database can't be reached right now.";
        if (typeof errorToast === "function") { errorToast(message); }
    });
})();

/* The account menu works on every page: its dialogs live on the garage page, so elsewhere it goes there and opens them (?open=…). */
function gbAccountMenu(which) {
    var fns = { profile: 'showAccountInformationModal', ownerProfile: 'showRootAccountInformationModal', household: 'showHouseholdModal', keys: 'showUserApiKeyModal' };
    var fn = window[fns[which]];
    if (typeof fn === 'function') {
        fn();
        return;
    }
    window.location.href = '/Home/Index?open=' + encodeURIComponent(which);
}
function gbLogOut() {
    $.post('/Login/LogOut', function (data) {
        if (data) {
            if (typeof resetEventHub === 'function') {
                resetEventHub();
            }
            window.location.href = data;
        }
    });
}

/* ==========================================================================
   Service goals (0.9). One repeating job made of reminders; everything is
   saved through /api/app/vehicles/{id}/goals, the same as the phone apps.
   ========================================================================== */
function gbApi(method, url, body) {
    return $.ajax({
        url: url,
        method: method,
        contentType: body === undefined ? undefined : 'application/json',
        data: body === undefined ? undefined : JSON.stringify(body),
        dataType: 'json'
    });
}
function gbApiError(xhr, fallback) {
    return (xhr && xhr.responseJSON && (xhr.responseJSON.error || xhr.responseJSON.message)) || fallback || 'Something went wrong.';
}
function gbGoalModal() {
    var modal = $('#gbGoalModal');
    if (modal.length == 0) {
        $('body').append('<div class="modal fade" id="gbGoalModal" tabindex="-1" aria-modal="true" role="dialog"><div class="modal-dialog modal-dialog-scrollable modal-lg modal-fullscreen-sm-down"><div class="modal-content" id="gbGoalModalContent"></div></div></div>');
        modal = $('#gbGoalModal');
    }
    return modal;
}
function gbOpenGoalEditor(vehicleId, goalId) {
    var url = `/Vehicle/GetGoalEditor?vehicleId=${encodeURIComponent(vehicleId)}` + (goalId ? `&goalId=${encodeURIComponent(goalId)}` : '');
    $.get(url, function (html) {
        var modal = gbGoalModal();
        $('#gbGoalModalContent').html(html);
        bootstrap.Modal.getOrCreateInstance(modal[0]).show();
    }).fail(function (xhr) { errorToast(gbApiError(xhr)); });
}
function gbAddGoal(vehicleId) { gbOpenGoalEditor(vehicleId, null); }
function gbEditGoal(vehicleId, goalId) { gbOpenGoalEditor(vehicleId, goalId); }
function gbGoalData() {
    try { return JSON.parse($('#gbGoalEditor').attr('data-gb-goal-editor') || '{}'); } catch (e) { return {}; }
}
function gbGoalEveryText(every, data) {
    if (!every) { return data.words.sameSchedule; }
    var parts = [];
    if (every.distance > 0) { parts.push(`${Number(every.distance).toLocaleString()} ${data.unit}`); }
    if (every.months > 0) { parts.push(every.months == 1 ? data.words.month : `${every.months} ${data.words.months}`); }
    return parts.length ? `${data.words.every} ${parts.join(` ${data.words.or} `)}` : data.words.sameSchedule;
}
function gbGoalNewLineRow(name, every, checked, removable) {
    var data = gbGoalData();
    var id = 'gbGoalNew' + Math.random().toString(36).slice(2, 9);
    var row = $('<li class="gb-goal-line gb-goal-line--new"></li>').attr('data-new-name', name).attr('data-every', every ? JSON.stringify(every) : '');
    row.append($('<input class="form-check-input" type="checkbox">').attr('id', id).prop('checked', checked));
    var label = $('<label class="form-check-label"></label>').attr('for', id);
    label.append($('<strong></strong>').text(name)).append($('<small></small>').text(gbGoalEveryText(every, data)));
    row.append(label);
    if (removable) {
        row.append($('<button type="button" class="btn btn-link btn-sm gb-goal-line-remove"><i class="bi bi-x-lg"></i></button>')
            .attr('aria-label', data.words.remove).attr('title', data.words.remove).on('click', function () { row.remove(); }));
    }
    return row;
}
function gbGoalPickStarter(button) {
    var data = gbGoalData();
    var key = $(button).attr('data-starter');
    $('.gb-goal-starter').attr('aria-checked', 'false').removeClass('selected');
    $(button).attr('aria-checked', 'true').addClass('selected');
    $('#gbGoalForm').prop('hidden', false);
    $('#gbGoalSave').prop('disabled', false);
    $('#gbGoalError').prop('hidden', true);
    var existing = key === 'existing';
    $('.gb-goal-field[data-for="existing"]').prop('hidden', !existing);
    $('.gb-goal-field[data-for="new"]').prop('hidden', existing);
    $('#gbGoalLines').empty();
    $('#gbGoalForm').attr('data-starter', existing ? '' : key).attr('data-mode', existing ? 'existing' : 'new');
    var starter = (data.starters || []).find(s => s.key === key);
    if (starter) {
        $('#gbGoalName').val(starter.name);
        $('#gbGoalDistance').val(starter.every.distance > 0 ? starter.every.distance : '');
        $('#gbGoalMonths').val(starter.every.months > 0 ? starter.every.months : '');
        $(`input[name="gbGoalKind"][value="${starter.kind}"]`).prop('checked', true);
        starter.lines.forEach(l => $('#gbGoalLines').append(gbGoalNewLineRow(l.name, l.every, l.suggested, false)));
        if (key === 'custom') {
            $('#gbGoalName').val('').trigger('focus');
        }
    } else if (existing) {
        $('input[name="gbGoalKind"][value="service"]').prop('checked', true);
        $('#gbGoalParent').trigger('focus');
    }
    gbGoalSyncExisting();
}
//A reminder picked as the job itself can't also be one of its lines.
function gbGoalSyncExisting() {
    var parentId = $('#gbGoalForm').attr('data-mode') === 'existing' ? $('#gbGoalParent').val() : '';
    $('.gb-goal-existing li[data-existing-id]').each(function () {
        var isParent = $(this).attr('data-existing-id') === parentId;
        $(this).prop('hidden', isParent);
        if (isParent) { $(this).find('input').prop('checked', false); }
    });
}
$(document).on('change', '#gbGoalParent', gbGoalSyncExisting);
function gbGoalAddLine() {
    var input = $('#gbGoalNewLine');
    var name = (input.val() || '').trim();
    if (!name) { return; }
    var duplicate = $('#gbGoalLines li').toArray().some(li => ($(li).attr('data-new-name') || $(li).find('strong').text()).toLowerCase() === name.toLowerCase());
    if (!duplicate) {
        $('#gbGoalLines').append(gbGoalNewLineRow(name, null, true, true));
    }
    input.val('').trigger('focus');
}
function gbGoalShowError(message) {
    $('#gbGoalError').text(message).prop('hidden', false);
}
function gbGoalSave() {
    var data = gbGoalData();
    var form = $('#gbGoalForm');
    var kind = $('input[name="gbGoalKind"]:checked').val() || 'service';
    var newLines = $('#gbGoalLines li.gb-goal-line--new').filter((i, li) => $(li).find('input').is(':checked')).toArray().map(li => {
        var every = $(li).attr('data-every');
        return every ? { name: $(li).attr('data-new-name'), every: JSON.parse(every) } : { name: $(li).attr('data-new-name') };
    });
    var attach = $('.gb-goal-existing li[data-existing-id]').filter((i, li) => !$(li).prop('hidden') && $(li).find('input').is(':checked')).toArray().map(li => Number($(li).attr('data-existing-id')));
    var save = $('#gbGoalSave').prop('disabled', true);
    var request;
    if (!data.goalId) {
        var body = { kind: kind, lines: newLines.concat(attach.map(id => ({ reminderId: id }))) };
        if (form.attr('data-mode') === 'existing') {
            var parentId = Number($('#gbGoalParent').val() || 0);
            if (!parentId) { save.prop('disabled', false); gbGoalShowError(data.words.needParent); return; }
            body.parentReminderId = parentId;
        } else {
            body.name = ($('#gbGoalName').val() || '').trim();
            var distance = Number($('#gbGoalDistance').val() || 0), months = Number($('#gbGoalMonths').val() || 0);
            if (!body.name) { save.prop('disabled', false); gbGoalShowError(data.words.needName); return; }
            if (distance <= 0 && months <= 0) { save.prop('disabled', false); gbGoalShowError(data.words.needEvery); return; }
            body.every = { distance: Math.max(0, Math.round(distance)), months: Math.max(0, Math.round(months)) };
            if (form.attr('data-starter') && form.attr('data-starter') !== 'custom') { body.starter = form.attr('data-starter'); }
        }
        request = gbApi('POST', `/api/app/vehicles/${data.vehicleId}/goals`, body);
    } else {
        var keep = $('#gbGoalLines li[data-reminder-id]').filter((i, li) => $(li).find('input').is(':checked')).toArray().map(li => Number($(li).attr('data-reminder-id')));
        request = gbApi('PUT', `/api/app/vehicles/${data.vehicleId}/goals/${encodeURIComponent(data.goalId)}`, { kind: kind, lines: keep.concat(attach), add: newLines });
    }
    request.done(function () {
        bootstrap.Modal.getOrCreateInstance(gbGoalModal()[0]).hide();
        successToast(data.goalId ? data.words.saved : data.words.created);
        gbSuggestCache = {};
        gbRefreshActiveTab();
    }).fail(function (xhr) {
        save.prop('disabled', false);
        gbGoalShowError(gbApiError(xhr));
    });
}
function gbGoalDelete(mode) {
    var data = gbGoalData();
    var go = function () {
        gbApi('DELETE', `/api/app/vehicles/${data.vehicleId}/goals/${encodeURIComponent(data.goalId)}?reminders=${mode}`).done(function (answer) {
            bootstrap.Modal.getOrCreateInstance(gbGoalModal()[0]).hide();
            if (answer && answer.notDeleted && answer.notDeleted.length) {
                errorToast(answer.notDeleted[0].error);
            } else {
                successToast(data.words.deleted);
            }
            gbRefreshActiveTab();
        }).fail(function (xhr) { gbGoalShowError(gbApiError(xhr)); });
    };
    if (mode === 'delete' && !window.confirm(data.words.confirmDeleteAll)) {
        return;
    }
    go();
}

/* ---------- logging a goal ---------- */
//The checklist that rides along with "Log it": which lines were done. Ticked lines roll forward with the job
//(upstream's own multi-reminder save), and the record's notes say what was done and what wasn't.
function gbGoalChecklistNote(goal, doneIds) {
    var done = goal.lines.filter(l => doneIds.indexOf(l.id) >= 0).map(l => l.name);
    //only lines that were due with the job: one that isn't due for years wasn't skipped
    var notDone = goal.lines.filter(l => l.dueWith && doneIds.indexOf(l.id) < 0).map(l => l.name);
    var parts = [];
    if (done.length) { parts.push(`${goal.labels.done}: ${done.join(', ')}`); }
    if (notDone.length) { parts.push(`${goal.labels.notDone}: ${notDone.join(', ')}`); }
    return parts.join('\n');
}
function gbGoalChecklist(goal, onChange) {
    var box = $('<div class="gb-goal-checklist"></div>');
    box.append($('<div class="gb-goal-checklist-head"></div>').append('<i class="bi bi-list-check"></i>').append($('<strong></strong>').text(goal.labels.title)));
    var list = $('<ul></ul>');
    goal.lines.forEach(function (line) {
        var id = 'gbGoalDone' + line.id;
        var item = $('<li></li>');
        var input = $('<input class="form-check-input" type="checkbox">').attr('id', id).attr('data-line-id', line.id).prop('checked', !!line.dueWith);
        var label = $('<label class="form-check-label"></label>').attr('for', id).append($('<span></span>').text(line.name));
        label.append($('<small></small>').text(line.recurring ? line.due : goal.labels.notRepeating));
        item.append(input).append(label);
        list.append(item);
    });
    box.append(list).append($('<p class="gb-goal-checklist-hint"></p>').text(goal.labels.hint));
    box.on('change', 'input', function () { onChange(gbGoalTicked(box)); });
    return box;
}
function gbGoalTicked(box) {
    return box.find('input:checked').toArray().map(x => Number($(x).attr('data-line-id')));
}
function gbLogGoal(button) {
    var goal;
    try { goal = JSON.parse($(button).attr('data-gb-goal')); } catch (e) { return; }
    var canLog = $(button).attr('data-gb-can-log') === '1' && $('#servicerecord-tab').length > 0 && !$('#servicerecord-tab').hasClass('d-none');
    gbCloseSheets();
    if (!canLog) {
        gbGoalMarkDone(goal);
        return;
    }
    var lastNote = '';
    var apply = function () {
        $('#serviceRecordDescription').val(goal.name).trigger('change');
        var sync = function (doneIds) {
            var rolling = goal.lines.filter(l => l.recurring && doneIds.indexOf(l.id) >= 0).map(l => l.id);
            recurringReminderRecordId = (goal.recurring ? [goal.parentId] : []).concat(rolling);
            var notes = $('#serviceRecordNotes');
            var note = gbGoalChecklistNote(goal, doneIds);
            var current = notes.val() || '';
            if (lastNote && current.indexOf(lastNote) >= 0) {
                current = current.replace(lastNote, note);
            } else if (note) {
                current = current.trim() ? `${current.trim()}\n\n${note}` : note;
            }
            notes.val(current.replace(/\n{3,}/g, '\n\n').trim()).trigger('input');
            lastNote = note;
        };
        if (goal.lines.length) {
            var checklist = gbGoalChecklist(goal, sync);
            $('.gb-goal-checklist, .gb-linked-reminder').remove();
            $('#serviceRecordDescription').after(checklist);
            sync(gbGoalTicked(checklist));
        } else {
            sync([]);
            if ($('.gb-linked-reminder').length == 0) {
                $('#serviceRecordDescription').after($('<div class="gb-callout mt-2 gb-linked-reminder"><i class="bi bi-arrow-repeat"></i><span></span></div>').find('span').text(goal.labels.hint).end());
            }
        }
    };
    var openWhenReady = function () { waitForElement('#serviceRecordDescription', apply, ''); };
    $('#serviceRecordModalContent').html('');
    if (gbCurrentTab() === 'servicerecord') {
        showAddServiceRecordModal();
        openWhenReady();
        return;
    }
    setBrowserHistory('add', '1');
    gbShowTab('servicerecord-tab');
    openWhenReady();
}
//Without the Service records section there's nothing to log: the job and the ticked lines just roll forward.
function gbGoalMarkDone(goal) {
    var modal = gbGoalModal();
    var content = $('#gbGoalModalContent').empty();
    content.append($('<div class="modal-header"></div>').append($('<h5 class="modal-title"></h5>').text(goal.name)).append('<button type="button" class="btn-close" data-bs-dismiss="modal"></button>'));
    var body = $('<div class="modal-body"></div>');
    var checklist = goal.lines.length ? gbGoalChecklist(goal, function () { }) : null;
    if (checklist) { body.append(checklist); }
    content.append(body);
    var footer = $('<div class="modal-footer"></div>');
    footer.append($('<button type="button" class="btn btn-secondary" data-bs-dismiss="modal"></button>').text(goal.labels.cancel));
    var confirmButton = $('<button type="button" class="btn btn-primary"></button>').text(goal.labels.confirm);
    footer.append(confirmButton);
    content.append(footer);
    confirmButton.on('click', function () {
        confirmButton.prop('disabled', true);
        var ids = (goal.recurring ? [goal.parentId] : []).concat(checklist ? goal.lines.filter(l => l.recurring && gbGoalTicked(checklist).indexOf(l.id) >= 0).map(l => l.id) : []);
        var next = function () {
            if (!ids.length) {
                bootstrap.Modal.getOrCreateInstance(modal[0]).hide();
                successToast(goal.labels.moved);
                gbRefreshActiveTab();
                return;
            }
            $.post(`/Vehicle/PushbackRecurringReminderRecord?reminderRecordId=${ids.shift()}`, function (data) {
                if (data && data.success === false) {
                    confirmButton.prop('disabled', false);
                    errorToast(data.message);
                    return;
                }
                next();
            }).fail(function (xhr) { confirmButton.prop('disabled', false); errorToast(gbApiError(xhr)); });
        };
        next();
    });
    bootstrap.Modal.getOrCreateInstance(modal[0]).show();
}

/* ---------- description suggestions ---------- */
//Description fields suggest what was logged on this car lately, then the shared list of service names
//(Settings > Records > Service types). A plain <datalist>: typing anything else still works.
var gbSuggestCache = {};
var gbSuggestFields = '#serviceRecordDescription, #collisionRecordDescription, #upgradeRecordDescription, #reminderDescription, #planRecordDescription, input[data-gb-suggest]';
function gbSuggestions(vehicleId) {
    var cached = gbSuggestCache[vehicleId];
    if (cached && Date.now() - cached.at < 60000) {
        return cached.promise;
    }
    var promise = gbApi('GET', `/api/app/vehicles/${vehicleId}/suggestions`).then(x => x.names || [], () => []);
    gbSuggestCache[vehicleId] = { at: Date.now(), promise: promise };
    return promise;
}
function gbAttachSuggestions(scope) {
    if (typeof GetVehicleId !== 'function') { return; }
    var vehicleId = GetVehicleId().vehicleId;
    var fields = $(scope).find(gbSuggestFields);
    if (!vehicleId || fields.length == 0) { return; }
    gbSuggestions(vehicleId).then(function (names) {
        var listId = `gbSuggest${vehicleId}`;
        var list = $('#' + listId);
        if (list.length == 0) {
            list = $('<datalist></datalist>').attr('id', listId).appendTo('body');
        }
        list.empty();
        names.forEach(n => list.append($('<option></option>').attr('value', n)));
        fields.attr('list', listId);
    });
}
$(document).on('shown.bs.modal', '.modal', function () {
    gbAttachSuggestions(this);
});
//A record just saved may have a new description to suggest next time.
$(document).ajaxSuccess(function (event, xhr, settings) {
    if (settings && settings.type === 'POST' && /\/Vehicle\/Save\w+RecordToVehicleId/.test(settings.url || '')) {
        gbSuggestCache = {};
    }
});

/* ---------- Settings > Records > Service types ---------- */
function gbCatalogLoad() {
    var box = $('#gbCatalog');
    if (box.length == 0) { return; }
    gbApi('GET', '/api/app/catalog/services').done(gbCatalogRender).fail(function (xhr) { box.find('.gb-catalog-list').text(gbApiError(xhr)); });
}
function gbCatalogRender(answer) {
    var box = $('#gbCatalog');
    var words = JSON.parse(box.attr('data-words') || '{}');
    var list = box.find('.gb-catalog-list').empty();
    var hidden = box.find('.gb-catalog-hidden').empty();
    (answer.items || []).forEach(function (item) {
        var chip = $('<span class="gb-catalog-chip"></span>').toggleClass('custom', !item.builtIn);
        chip.append($('<span></span>').text(item.name));
        if (item.hidden) {
            chip.append($('<button type="button" class="btn btn-link btn-sm"></button>').text(words.restore).on('click', () => gbCatalogAdd(item.key)));
            hidden.append(chip);
            return;
        }
        if (item.canRemove) {
            chip.append($('<button type="button" class="btn btn-link btn-sm gb-catalog-remove"><i class="bi bi-x-lg"></i></button>')
                .attr('aria-label', `${words.remove} ${item.name}`).attr('title', words.remove).on('click', () => gbCatalogRemove(item.key)));
        }
        list.append(chip);
    });
    box.find('.gb-catalog-hidden-wrap').prop('hidden', hidden.children().length == 0);
}
function gbCatalogAdd(name) {
    var input = $('#gbCatalogNew');
    name = (name || input.val() || '').trim();
    if (!name) { return; }
    gbApi('POST', '/api/app/catalog/services', { name: name }).done(function (answer) {
        input.val('');
        gbSuggestCache = {};
        gbCatalogRender(answer);
        gbShowSaved();
    }).fail(function (xhr) { errorToast(gbApiError(xhr)); });
}
function gbCatalogRemove(key) {
    gbApi('DELETE', `/api/app/catalog/services?name=${encodeURIComponent(key)}`).done(function (answer) {
        gbSuggestCache = {};
        gbCatalogRender(answer);
        gbShowSaved();
    }).fail(function (xhr) { errorToast(gbApiError(xhr)); });
}

/* ?goal=new or ?goal=<id> on a vehicle page opens the goal dialog (the phone apps link here to set goals up). */
$(function () {
    var goal = new URLSearchParams(window.location.search).get('goal');
    if (!goal || typeof GetVehicleId !== 'function' || !GetVehicleId().vehicleId) { return; }
    var vehicleId = GetVehicleId().vehicleId;
    if (/^[a-z0-9]{1,40}$/i.test(goal)) {
        gbOpenGoalEditor(vehicleId, goal === 'new' ? null : goal);
    }
});

/* ==========================================================================
   VINs (0.14): the label under a car's name, the field in the vehicle dialog
   that fills in the rest, and the cars CANary found that aren't here yet.
   ========================================================================== */
function gbToggleVin(button) {
    var open = button.getAttribute('aria-expanded') !== 'true';
    var fold = document.getElementById(button.getAttribute('aria-controls'));
    button.setAttribute('aria-expanded', open ? 'true' : 'false');
    $(button).find('span').text(open ? button.dataset.hide : button.dataset.show);
    fold.classList.toggle('open', open);
    fold.inert = !open;
}
function gbCopyText(text, done) {
    if (navigator.clipboard && window.isSecureContext) {
        navigator.clipboard.writeText(text).then(done, function () { gbCopyFallback(text) && done(); });
    } else if (gbCopyFallback(text)) { /* plain http on a home network has no clipboard API */
        done();
    }
}
function gbCopyFallback(text) {
    var box = $('<textarea readonly style="position:fixed;top:0;left:-999px"></textarea>').val(text).appendTo('body');
    box[0].select();
    var ok = false;
    try { ok = document.execCommand('copy'); } catch (e) { ok = false; }
    box.remove();
    return ok;
}
function gbCopyVin(button) {
    var label = $(button).closest('.gb-vin-label');
    gbCopyText(label.find('.gb-vin-text').text(), function () {
        /* said on the label itself: a toast would cover the VIN on a phone */
        var icon = $(button).find('i').attr('class', 'bi bi-check-lg'), word = label.find('.gb-vin-word');
        button.classList.add('done');
        word.text(button.dataset.done).addClass('done');
        clearTimeout(button.gbTimer);
        button.gbTimer = setTimeout(function () {
            icon.attr('class', 'bi bi-clipboard');
            button.classList.remove('done');
            word.text('VIN').removeClass('done');
        }, 1800);
    });
}
function gbAddVin(vehicleId) {
    $(document).one('shown.bs.modal', '#editVehicleModal', function () { gbVinInput().trigger('focus'); });
    editVehicle(vehicleId);
}

/* The dialog. A VIN kept in an extra field stays there and gets the same help. */
function gbVinInput() {
    var own = $('#inputVin');
    if (own.length) { return own; }
    return $('.gb-vin-field').closest('.modal-body').find('.extra-field').filter(function () {
        return /^(vin|vinnumber|vehicleidentificationnumber|fin|fahrgestellnummer)$/i.test($(this).children('label').text().replace(/[^a-z]/gi, ''));
    }).find('input').first();
}
function gbVinClean(text) {
    var kept = String(text || '').toUpperCase().replace(/[^A-Z0-9]/g, '');
    return kept.length === 18 && kept[0] === 'I' ? kept.slice(1) : kept; /* an import label's barcode starts with an I */
}
function gbVinValue() { return gbVinClean(gbVinInput().val()); }
function gbVinHint(text, kind) {
    $('.gb-vin-hint').text(text || '').attr('data-kind', kind || '');
}
function gbVinInit(vin) {
    var box = $('.gb-vin-field'), input = gbVinInput();
    if (!box.length || !input.length) { return; }
    if (!input.val() && vin) { input.val(vin); }
    if (!$('#inputVin').length) {
        /* the extra field: its own label and place, our buttons beside it */
        input.attr({ autocapitalize: 'characters', autocomplete: 'off', spellcheck: 'false' }).addClass('gb-vin-input');
        if (!input.parent().hasClass('input-group')) {
            input.wrap('<div class="input-group"></div>').parent()
                .append('<button type="button" class="btn btn-secondary d-none" data-vin="scan" onclick="gbVinScan()"><i class="bi bi-upc-scan"></i></button>')
                .append($('<button type="button" class="btn btn-secondary" data-vin="fill" onclick="gbVinLookUp(true)"></button>').text(box.data('fill')))
                .after(box.find('.gb-vin-hint'));
        }
    }
    input.off('.gbvin').on('input.gbvin', function () {
        var v = gbVinValue();
        input.removeClass('is-invalid');
        if (!v) { return gbVinHint(''); }
        if (v.length === 17) { return gbVinLookUp(false); }
        gbVinHint(/[IOQ]/.test(v) ? box.data('letters') : v.length + ' ' + box.data('short'), /[IOQ]/.test(v) ? 'warn' : '');
    }).on('blur.gbvin', function () { input.val(gbVinValue()); });
    if ('BarcodeDetector' in window && window.isSecureContext && navigator.mediaDevices) {
        $('[data-vin=scan]').removeClass('d-none');
    }
}
/* Fills in what the VIN says. Only empty fields, and those it filled in itself: what someone typed stays. */
function gbVinLookUp(asked) {
    var box = $('.gb-vin-field'), v = gbVinValue(), button = $('[data-vin=fill]');
    if (v.length < 5) { gbVinInput().trigger('focus'); return; }
    if (v.length === 17 && /[IOQ]/.test(v)) { return gbVinHint(box.data('letters'), 'warn'); }
    button.prop('disabled', true);
    gbApi('GET', '/api/app/vin/' + encodeURIComponent(v)).done(function (d) {
        if (gbVinValue() !== v) { return; } /* they went on typing */
        var filled = 0;
        [['#inputYear', d.year], ['#inputMake', d.make], ['#inputModel', d.model]].forEach(function (f) {
            var field = $(f[0]);
            if (!f[1]) { return; }
            filled++;
            if (!field.val() || field.attr('data-from-vin')) { field.val(f[1]).attr('data-from-vin', '1').removeClass('is-invalid'); }
        });
        if (d.fuelType && (box.data('new') || asked)) { $('#inputFuelType').val(d.fuelType); }
        var self = typeof getVehicleModelData === 'function' ? getVehicleModelData().id : 0;
        if (d.vehicle && d.vehicle.id !== self) { return gbVinHint(d.vehicle.name + ' ' + box.data('known'), 'warn'); }
        if (d.checkDigit === false && box.data('read') !== v) { return gbVinHint(box.data('check'), 'warn'); } /* one the car said itself is right */
        var car = [d.year, d.make, d.model].filter(Boolean).join(' ');
        gbVinHint(filled ? car + (d.details ? ': ' + d.details : '') : asked ? box.data('nothing') : '', filled ? 'ok' : '');
    }).fail(function () {
        if (asked) { gbVinHint(box.data('offline'), 'warn'); }
    }).always(function () { button.prop('disabled', false); });
}
$(document).on('input', '#inputYear, #inputMake, #inputModel', function () { this.removeAttribute('data-from-vin'); });

/* The barcode in the door frame, with the camera: where the browser can read barcodes itself (Chrome on Android). */
function gbVinScan() {
    var modal = $('<div class="gb-scan" role="dialog" aria-modal="true"><video playsinline muted></video><div class="gb-scan-frame"></div><p></p><button type="button" class="btn btn-secondary"></button></div>').appendTo('body');
    var box = $('.gb-vin-field'), video = modal.find('video')[0], stream = null, over = false;
    modal.find('p').text(box.data('aim'));
    function close() {
        over = true;
        if (stream) { stream.getTracks().forEach(function (t) { t.stop(); }); }
        modal.remove();
        $(document).off('keydown.gbscan');
    }
    modal.find('button').text(box.data('cancel')).on('click', close);
    $(document).on('keydown.gbscan', function (e) { if (e.key === 'Escape') { e.stopImmediatePropagation(); close(); } });
    navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment', width: { ideal: 1920 }, height: { ideal: 1080 } } }).then(function (s) {
        stream = s;
        if (over) { return close(); }
        video.srcObject = s;
        return video.play().then(function () { return BarcodeDetector.getSupportedFormats(); }).then(function (all) {
            var reader = new BarcodeDetector({ formats: ['code_39', 'code_128', 'data_matrix', 'qr_code'].filter(function (f) { return all.indexOf(f) >= 0; }) });
            (function look() {
                if (over) { return; }
                reader.detect(video).then(function (codes) {
                    var hit = codes.map(function (c) { return gbVinIn(c.rawValue); }).filter(Boolean)[0];
                    if (hit) {
                        close();
                        gbVinInput().val(hit);
                        gbVinLookUp(false);
                    } else { setTimeout(look, 120); }
                }, function () { setTimeout(look, 400); });
            })();
        });
    }).catch(function () {
        close();
        errorToast(box.data('nocamera'));
    });
}
/* A code can hold more than the VIN (a QR code with the car's papers): the 17 characters that can be one. */
function gbVinIn(text) {
    var t = String(text || '').toUpperCase();
    var m = t.match(/(?:^|[^A-Z0-9])I?([A-HJ-NPR-Z0-9]{17})(?![A-Z0-9])/);
    return m && /[A-Z]/.test(m[1]) && /[0-9]/.test(m[1]) ? m[1] : '';
}

/* "It's in another car": which car a CANary is in, said by hand. Asks first: its drives move along. */
function gbPutDevice(select, done) {
    var vehicleId = Number(select.value), name = $(select).find('option:selected').text();
    if (!vehicleId) { return; }
    Swal.fire({
        title: 'CANary is in the ' + name + '?',
        text: 'From now on its drives go there, and the ones it recorded with the same VIN move along. If this car gives CANary a VIN, it is saved to the ' + name + '.',
        showCancelButton: true, confirmButtonText: 'Yes, it is', cancelButtonText: 'Keep as it is'
    }).then(function (r) {
        if (!r.isConfirmed) { select.value = ''; return; }
        gbApi('POST', '/api/app/canary/devices/' + encodeURIComponent(select.dataset.device) + '/car', { vehicleId: vehicleId })
            .done(function (d) { successToast(d.drives > 0 ? d.name + ': ' + d.drives + (d.drives === 1 ? ' drive' : ' drives') + ' moved' : d.name); done(); })
            .fail(function (x) { select.value = ''; errorToast(gbApiError(x)); });
    });
}

/* ───── a car CANary found that isn't in the garage ───── */
function gbNewCarAsk(id, ask) {
    $('#gbNewCar_' + id + ' .gb-newcar-actions').prop('hidden', ask);
    $('#gbNewCar_' + id + ' .gb-newcar-ask').prop('hidden', !ask);
}
function gbNewCarDone(id, message) {
    $('#gbNewCar_' + id).addClass('gone');
    successToast(message);
    setTimeout(loadGarage, 250);
}
function gbNewCarClaim(id, vehicleId) {
    if (!vehicleId) { return; }
    gbApi('POST', '/api/app/canary/cars/' + id + '/claim', { vehicleId: Number(vehicleId) })
        .done(function (d) { gbNewCarDone(id, d.name); }).fail(function (xhr) { errorToast(gbApiError(xhr)); loadGarage(); });
}
/* From the list: asked once more, for a list moves with the arrow keys and under a thumb. */
function gbNewCarPick(id, select) {
    var vehicleId = Number(select.value), name = $(select).find('option:selected').text();
    if (!vehicleId) { return; }
    Swal.fire({
        title: 'It is the ' + name + '?',
        text: 'The drives kept for this car go to the ' + name + ', and it gets the VIN if it has none.',
        showCancelButton: true, confirmButtonText: 'Yes, it is', cancelButtonText: 'Cancel'
    }).then(function (r) {
        if (r.isConfirmed) { gbNewCarClaim(id, vehicleId); } else { select.value = ''; }
    });
}
function gbNewCarDismiss(id) {
    gbApi('POST', '/api/app/canary/cars/' + id + '/dismiss', {})
        .done(function () { $('#gbNewCar_' + id).addClass('gone'); setTimeout(loadGarage, 250); }).fail(function (xhr) { errorToast(gbApiError(xhr)); loadGarage(); });
}
/* The normal "Add vehicle" dialog, filled in. With a VIN the server joins the two by itself; without one it is told. */
function gbNewCarAdd(button) {
    var car = JSON.parse(button.dataset.car);
    $(document).off('shown.bs.modal.gbnew').one('shown.bs.modal.gbnew', '#addVehicleModal', function () {
        if (car.year) { $('#inputYear').val(car.year).attr('data-from-vin', '1'); }
        if (car.make) { $('#inputMake').val(car.make).attr('data-from-vin', '1'); }
        if (car.model) { $('#inputModel').val(car.model).attr('data-from-vin', '1'); }
        if (car.fuel) { $('#inputFuelType').val(car.fuel); }
        if (car.vin) {
            $('.gb-vin-field').data('read', car.vin);
            gbVinInput().val(car.vin);
            gbVinLookUp(false);
        } else {
            $(document).off('ajaxSuccess.gbnew').on('ajaxSuccess.gbnew', function (e, xhr, settings) {
                if (settings.url !== '/Vehicle/SaveVehicle' || !xhr.responseJSON || !xhr.responseJSON.success) { return; }
                $(document).off('ajaxSuccess.gbnew');
                gbApi('POST', '/api/app/canary/cars/' + car.id + '/claim', { newest: true }).always(loadGarage);
            });
            $('#addVehicleModal').one('hidden.bs.modal', function () { setTimeout(function () { $(document).off('ajaxSuccess.gbnew'); }, 2000); });
        }
        $(car.model ? '#inputLicensePlate' : '#inputModel').trigger('focus');
    });
    showAddVehicleModal();
}
