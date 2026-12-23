/* Glovebox's admin page (/Admin): people, phones and keys, CANary devices, sign-in and the server.
   Every change is saved as it is made and the page's sections are fetched again afterwards, so what
   shows is always what the server holds. Upstream's own /Admin/<action> addresses do the household,
   the admin flag, deleting people and invite codes; the rest are Glovebox's (ServerAdminController). */

var gbAdmin = { data: null, person: null, reopenPerson: false, carsTimer: null };

function adminData() {
    if (!gbAdmin.data) {
        try {
            gbAdmin.data = JSON.parse($('#adminData').text() || '{}');
        } catch (e) {
            gbAdmin.data = {};
        }
    }
    return gbAdmin.data;
}
function adminEsc(t) { return $('<div>').text(t == null ? '' : String(t)).html(); }
function adminAttr(t) { return adminEsc(t).replace(/"/g, '&quot;').replace(/'/g, '&#39;'); }
function adminInitials(name) {
    var parts = String(name || '?').trim().split(/[\s._-]+/).filter(Boolean);
    return (parts.length >= 2 ? parts[0][0] + parts[1][0] : String(name || '?').trim().slice(0, 2)).toUpperCase();
}
function adminAgo(unix) {
    if (!unix) return 'never';
    var s = Math.floor(Date.now() / 1000) - unix;
    if (s < 90) return 'just now';
    if (s < 3600) return Math.floor(s / 60) + ' min ago';
    if (s < 86400) return Math.floor(s / 3600) + ' h ago';
    if (s < 14 * 86400) { var d = Math.floor(s / 86400); return d + ' day' + (d == 1 ? '' : 's') + ' ago'; }
    return new Date(unix * 1000).toLocaleDateString(undefined, { month: 'short', day: 'numeric', year: 'numeric' });
}

/* A POST that resolves with the answer when it worked and shows the server's reason when it didn't.
   Understands Glovebox's {ok, error}, upstream's {success, message} and upstream's bare true/false. */
function adminPost(url, data) {
    return new Promise(function (resolve, reject) {
        $.ajax({ url: url, type: 'POST', data: data || {}, traditional: true, dataType: 'json' })
            .done(function (r) {
                if (r === true || (r && (r.ok === true || r.success === true))) {
                    resolve(r);
                } else {
                    var msg = (r && (r.error || r.message)) || genericErrorMessage();
                    errorToast(msg);
                    reject(msg);
                }
            })
            .fail(function (x) {
                var r = x.responseJSON;
                var msg = (r && (r.error || r.message)) || genericErrorMessage();
                errorToast(msg);
                reject(msg);
            });
    });
}

/* ───────────── sections ───────────── */

function adminShow(section, smooth) {
    if (!$(`[data-settings-section="${section}"]`).length) section = 'overview';
    var nav = $('.gb-admin .gb-settings-nav [data-settings-page]');
    nav.removeClass('active').removeAttr('aria-current');
    nav.filter(`[data-settings-page="${section}"]`).addClass('active').attr('aria-current', 'page');
    $('.gb-admin [data-settings-section]').removeClass('active');
    $(`.gb-admin [data-settings-section="${section}"]`).addClass('active');
    try { sessionStorage.setItem('adminSection', section); } catch (e) { }
    if (window.location.hash != '#' + section) window.history.replaceState(null, '', '#' + section);
    adminCenterTab(smooth);
}

/* On a phone the sections are a row of tabs that scrolls sideways: keep the open one in view, however it was
   opened (a tap, a link with #section, a button on the overview, coming back to the page). */
function adminCenterTab(smooth) {
    var nav = document.querySelector('.gb-admin .gb-settings-nav');
    var item = nav && nav.querySelector('[data-settings-page].active');
    if (!item || getComputedStyle(nav).flexDirection != 'row') return;
    var left = Math.max(0, item.offsetLeft - (nav.clientWidth - item.offsetWidth) / 2);
    nav.scrollTo({ left: left, behavior: smooth && !window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'smooth' : 'auto' });
}

/* Fetches the page again and swaps in each section, the status line and the data the dialogs use.
   Nothing in the fetched page runs: it's parsed, not loaded. */
function adminRefresh() {
    return $.get('/Admin', function (html) {
        var doc = new DOMParser().parseFromString(html, 'text/html');
        doc.querySelectorAll('[data-admin-part]').forEach(function (src) {
            var here = document.querySelector(`[data-admin-part="${src.getAttribute('data-admin-part')}"]`);
            if (here) here.innerHTML = src.innerHTML;
        });
        var head = doc.querySelector('.gb-admin .gb-garage-head');
        if (head) $('.gb-admin .gb-garage-head').html(head.innerHTML);
        var json = doc.getElementById('adminData');
        if (json) {
            $('#adminData').text(json.textContent);
            gbAdmin.data = null;
        }
        if (gbAdmin.person) {
            var fresh = adminUser(gbAdmin.person.id);
            if (fresh) {
                gbAdmin.person = fresh;
                adminFillPerson(fresh, true);
            }
        }
    });
}

$(function () {
    $(document).on('click', '.gb-admin .gb-settings-nav [data-settings-page]', function () {
        adminShow($(this).attr('data-settings-page'), true);
        if (getComputedStyle(this.parentElement).flexDirection == 'row') window.scrollTo({ top: 0, behavior: 'auto' });
    });
    $(document).on('click', '[data-admin-go]', function () {
        adminShow($(this).attr('data-admin-go'), true);
        window.scrollTo({ top: 0, behavior: 'smooth' });
    });
    var start = (window.location.hash || '').replace('#', '');
    if (!start) {
        try { start = sessionStorage.getItem('adminSection') || ''; } catch (e) { }
    }
    adminShow(start || 'overview');
    window.addEventListener('hashchange', function () {
        var wanted = (window.location.hash || '').replace('#', '');
        if (wanted) adminShow(wanted);
    });
    $('#adminPersonModal').on('hidden.bs.modal', function () {
        if (!gbAdmin.reopenPerson) gbAdmin.person = null;
    });
});

/* ───────────── small pieces ───────────── */

function adminCopy(text, btn) {
    function done() {
        successToast('Copied');
        if (btn) {
            var old = $(btn).html();
            $(btn).html('<i class="bi bi-check2"></i>Copied');
            setTimeout(function () { $(btn).html(old); }, 1500);
        }
    }
    if (navigator.clipboard && window.isSecureContext) {
        navigator.clipboard.writeText(text).then(done, function () { adminCopyFallback(text) && done(); });
    } else if (adminCopyFallback(text)) {
        done();
    }
}
function adminCopyFallback(text) {
    var area = document.createElement('textarea');
    area.value = text;
    area.setAttribute('readonly', '');
    area.style.position = 'fixed';
    area.style.opacity = '0';
    (document.querySelector('.swal2-container') || document.body).appendChild(area);
    area.select();
    var ok = false;
    try { ok = document.execCommand('copy'); } catch (e) { }
    area.remove();
    if (!ok) errorToast('Copy it by hand: this browser won\'t copy here.');
    return ok;
}
function adminShare(title, text, url) {
    if (navigator.share) {
        navigator.share({ title: title, text: text, url: url }).catch(function () { });
    } else {
        adminCopy(url || text);
    }
}
function adminQr(text) {
    var qr = qrcode(0, 'M');
    qr.addData(text);
    qr.make();
    return qr.createSvgTag(5, 8);
}
/* A password that's easy to read out and type on a phone: no 0/O or 1/l, in groups of four. */
function adminMakePassword(inputId) {
    var alphabet = 'abcdefghjkmnpqrstuvwxyz23456789';
    var bytes = new Uint32Array(12);
    window.crypto.getRandomValues(bytes);
    var out = '';
    for (var i = 0; i < 12; i++) {
        if (i && i % 4 == 0) out += '-';
        out += alphabet[bytes[i] % alphabet.length];
    }
    $('#' + inputId).val(out).trigger('input').focus();
    return out;
}
function adminCarBoxes(target, selected, prefix) {
    var vehicles = adminData().vehicles || [];
    if (!vehicles.length) {
        $(target).html('<p class="gb-admin-help m-0">No cars in Glovebox yet.</p>');
        return;
    }
    var html = vehicles.map(function (v) {
        var id = prefix + v.id;
        return `<label class="gb-admin-car${v.sold ? ' sold' : ''}" for="${id}">
                    <input class="form-check-input" type="checkbox" id="${id}" value="${v.id}" ${selected.includes(v.id) ? 'checked' : ''}>
                    <span>${adminEsc(v.name)}${v.sold ? ' <small>sold</small>' : ''}</span>
                </label>`;
    }).join('');
    if (vehicles.length > 2) {
        html += `<div class="gb-admin-cars-all"><button type="button" class="btn btn-sm btn-ghost" data-all="1">All</button><button type="button" class="btn btn-sm btn-ghost" data-all="0">None</button></div>`;
    }
    $(target).html(html);
}
function adminCheckedCars(target) {
    return $(target).find('input[type=checkbox]:checked').map(function () { return parseInt(this.value, 10); }).toArray();
}
$(document).on('click', '.gb-admin-cars-all [data-all]', function () {
    var on = $(this).attr('data-all') == '1';
    var box = $(this).closest('.gb-admin-cars');
    box.find('input[type=checkbox]').prop('checked', on);
    box.find('input[type=checkbox]').first().trigger('change');
});

/* ───────────── people ───────────── */

function adminUser(id) { return (adminData().users || []).find(function (u) { return u.id === id; }); }
function adminPerson() { return gbAdmin.person || {}; }

function adminAddPerson() {
    $('#aaName, #aaEmail, #aaPassword').val('');
    $('#aaAdmin').prop('checked', false);
    adminCarBoxes('#aaCars', (adminData().vehicles || []).filter(function (v) { return !v.sold; }).map(function (v) { return v.id; }), 'aaCar');
    bootstrap.Modal.getOrCreateInstance(document.getElementById('adminAddModal')).show();
    setTimeout(function () { $('#aaName').focus(); }, 300);
}

function adminAddPersonSave() {
    var name = $('#aaName').val().trim();
    var password = $('#aaPassword').val();
    if (!name) { $('#aaName').addClass('is-invalid').focus(); return; }
    $('#aaName').removeClass('is-invalid');
    if (password.length < 8) { $('#aaPassword').addClass('is-invalid').focus(); errorToast('Use a password of at least 8 characters, or tap Make one up.'); return; }
    $('#aaPassword').removeClass('is-invalid');
    var btn = $('#aaSave').prop('disabled', true);
    adminPost('/Admin/AddUser', {
        userName: name,
        email: $('#aaEmail').val().trim(),
        password: password,
        isAdmin: $('#aaAdmin').is(':checked'),
        vehicleIds: adminCheckedCars('#aaCars')
    }).then(function (r) {
        bootstrap.Modal.getOrCreateInstance(document.getElementById('adminAddModal')).hide();
        adminRefresh();
        adminHandOff(r.user.id, r.user.name, password, r.server);
    }).catch(function () { }).finally(function () { btn.prop('disabled', false); });
}

/* What to pass on to someone who was just added, and the quickest way: linking their phone. */
function adminHandOff(id, name, password, server) {
    var text = `Glovebox: ${server}\nUser name: ${name}\nPassword: ${password}`;
    Swal.fire({
        title: `${adminEsc(name)} can sign in now`,
        html: `<div class="gb-admin-handoff">
                 <dl>
                   <div><dt>Address</dt><dd><code>${adminEsc(server)}</code></dd></div>
                   <div><dt>User name</dt><dd><code>${adminEsc(name)}</code></dd></div>
                   <div><dt>Password</dt><dd><code>${adminEsc(password)}</code></dd></div>
                 </dl>
                 <div class="gb-admin-handoff-actions">
                   <button type="button" class="btn btn-sm btn-secondary" id="swHandCopy"><i class="bi bi-clipboard"></i>Copy all three</button>
                   ${navigator.share ? '<button type="button" class="btn btn-sm btn-secondary" id="swHandShare"><i class="bi bi-share"></i>Share</button>' : ''}
                 </div>
                 <p>The password isn't shown again. Easiest next step: link their phone, and the Glovebox app signs in as ${adminEsc(name)} without typing any of this.</p>
               </div>`,
        showCancelButton: true,
        confirmButtonText: '<i class="bi bi-qr-code me-1"></i> Link their phone',
        cancelButtonText: 'Done',
        didOpen: function () {
            $('#swHandCopy').on('click', function () { adminCopy(text, this); });
            $('#swHandShare').on('click', function () { adminShare('Glovebox sign-in', text); });
        }
    }).then(function (r) {
        if (r.isConfirmed) setTimeout(function () { adminLinkPhone(id, name); }, 150);
    });
}

function adminOpenPerson(id) {
    var u = adminUser(id);
    if (!u) return;
    gbAdmin.person = u;
    adminFillPerson(u, false);
    bootstrap.Modal.getOrCreateInstance(document.getElementById('adminPersonModal')).show();
}

function adminFillPerson(u, refreshing) {
    var data = adminData();
    $('#apAvatar').text(adminInitials(u.name));
    $('#apTitle').text(u.name);
    var bits = [u.admin ? 'Admin' : 'Can see the cars ticked below', u.lastActive ? 'phone used ' + adminAgo(u.lastActive) : null].filter(Boolean);
    $('#apSubtitle').text(bits.join(' · '));
    if (!refreshing || !$('#apName').is(':focus')) $('#apName').val(u.name);
    if (!refreshing || !$('#apEmail').is(':focus')) $('#apEmail').val(u.email);
    $('#apAdmin').prop('checked', !!u.admin);
    if (!refreshing) {
        adminCarBoxes('#apCars', u.cars || [], 'apCar');
        $('#apPassword').val('');
    }
    var more = (u.visible || 0) - (u.cars || []).length;
    $('#apCarsHelp').text(more > 0 ? `Also sees ${more} more through their household.` : (u.cars || []).length == 0 ? 'Nothing ticked: they see an empty garage.' : 'They can see and edit the ticked cars. Changes save as you tick.');
    $('#apPasswordState').text(u.password
        ? 'They sign in with a password. If they forgot it, set a new one and pass it on. Their phones stay signed in.'
        : 'They sign in through single sign-on. Setting a password lets them sign in with one too.');
    var keys = (data.keys || []).filter(function (k) { return k.user === u.id; });
    $('#apKeys').html(keys.length ? keys.map(function (k) {
        var icon = k.kind == 'phone' ? 'bi-phone' : k.kind == 'canary' ? 'bi-activity' : 'bi-key';
        var title = k.kind == 'canary' && k.vehicle ? k.vehicle : k.name;
        return `<div class="gb-row gb-admin-key">
                    <span class="gb-admin-key-icon"><i class="bi ${icon}"></i></span>
                    <div class="gb-row-text"><strong>${adminEsc(title)}</strong><p>${k.kind == 'phone' ? 'Phone' : k.kind == 'canary' ? 'CANary device' : adminEsc(k.access) + ' key'} · ${k.lastUsed ? 'used ' + adminAgo(k.lastUsed) : k.madeAt ? 'not used yet' : 'not used since ' + adminEsc(data.keysSince || '')}</p></div>
                    <div class="gb-row-control"><button type="button" class="btn btn-sm btn-ghost gb-admin-danger" data-revoke-key="${k.id}" data-name="${adminAttr(title)}" data-kind="${adminAttr(k.kind)}"><i class="bi bi-x-circle"></i>Remove</button></div>
                </div>`;
    }).join('') : '<div class="gb-row"><div class="gb-row-text"><p class="m-0">No phone is signed in as them yet.</p></div></div>');
    $('#apDeleteRow').toggle(!u.you);
}

function adminSaveDetails() {
    var u = adminPerson();
    adminPost('/Admin/EditUser', { userId: u.id, userName: $('#apName').val().trim(), email: $('#apEmail').val().trim() })
        .then(function () { gbShowSaved(); adminRefresh(); }).catch(function () { });
}

function adminSetAdmin(input) {
    var u = adminPerson();
    var wanted = input.checked;
    function save() {
        adminPost('/Admin/UpdateUserAdminStatus', { userId: u.id, isAdmin: wanted })
            .then(function () {
                gbShowSaved();
                if (u.you && !wanted) { window.location.href = '/Home'; return; }
                adminRefresh();
            })
            .catch(function () { input.checked = !wanted; });
    }
    if (u.you && !wanted) {
        Swal.fire({ title: 'Stop being an admin?', text: 'You lose this page straight away. Another admin or the owner account can make you one again.', showCancelButton: true, confirmButtonText: 'Stop being an admin' })
            .then(function (r) { if (r.isConfirmed) save(); else input.checked = true; });
    } else {
        save();
    }
}

$(document).on('change', '#apCars input[type=checkbox]', function () {
    clearTimeout(gbAdmin.carsTimer);
    gbAdmin.carsTimer = setTimeout(function () {
        var u = adminPerson();
        adminPost('/Admin/SetUserVehicles', { userId: u.id, vehicleIds: adminCheckedCars('#apCars') })
            .then(function () { gbShowSaved(); adminRefresh(); }).catch(function () { adminRefresh(); });
    }, 450);
});

function adminSavePassword() {
    var u = adminPerson();
    var password = $('#apPassword').val();
    if (password.length < 8) { $('#apPassword').addClass('is-invalid').focus(); errorToast('Use a password of at least 8 characters.'); return; }
    $('#apPassword').removeClass('is-invalid');
    adminPost('/Admin/SetUserPassword', { userId: u.id, password: password }).then(function () {
        $('#apPassword').val('');
        var text = `Glovebox: ${adminData().server}\nUser name: ${u.name}\nPassword: ${password}`;
        Swal.fire({
            icon: 'success',
            title: 'Password set',
            html: `<p>${adminEsc(u.name)} can sign in with it now.</p><p><code class="gb-admin-big">${adminEsc(password)}</code></p>`,
            showDenyButton: true,
            denyButtonText: '<i class="bi bi-clipboard me-1"></i> Copy',
            denyButtonColor: '#4A5869',
            confirmButtonText: 'Done',
            preDeny: function () { adminCopy(text); return false; }
        });
        adminRefresh();
    }).catch(function () { });
}

function adminDeletePerson() {
    var u = adminPerson();
    Swal.fire({
        title: `Delete ${adminEsc(u.name)}?`,
        text: 'Their sign-in, phones, keys and household go, for good. The cars and every record stay.',
        showCancelButton: true,
        confirmButtonText: 'Delete',
        confirmButtonColor: '#dc3545'
    }).then(function (r) {
        if (!r.isConfirmed) return;
        adminPost('/Admin/DeleteUser?userId=' + encodeURIComponent(u.id), {}).then(function () {
            bootstrap.Modal.getOrCreateInstance(document.getElementById('adminPersonModal')).hide();
            gbAdmin.person = null;
            successToast(`${u.name} was deleted`);
            adminRefresh();
        }).catch(function () { });
    });
}

/* Upstream's household dialog, with the functions its markup calls. */
function adminHousehold(userId) {
    $.get('/Admin/GetUserHouseholdModal?userId=' + encodeURIComponent(userId), function (html) {
        $('#householdModalContent').html(html);
        gbAdmin.reopenPerson = !!gbAdmin.person;
        bootstrap.Modal.getOrCreateInstance(document.getElementById('adminPersonModal')).hide();
        bootstrap.Modal.getOrCreateInstance(document.getElementById('householdModal')).show();
    });
}
function hideHouseholdModal() {
    bootstrap.Modal.getOrCreateInstance(document.getElementById('householdModal')).hide();
    if (gbAdmin.reopenPerson && gbAdmin.person) {
        gbAdmin.reopenPerson = false;
        adminRefresh();
        bootstrap.Modal.getOrCreateInstance(document.getElementById('adminPersonModal')).show();
    }
}
function adminAddUserToHousehold(parentUserId) {
    Swal.fire({
        title: 'Add to the household',
        html: '<input type="text" id="swHouseholdUser" class="swal2-input" placeholder="Their user name" onkeydown="handleSwalEnter(event)">',
        confirmButtonText: 'Add',
        showCancelButton: true,
        focusConfirm: false,
        preConfirm: function () {
            var name = $('#swHouseholdUser').val().trim();
            if (!name) Swal.showValidationMessage('Enter a user name');
            return name;
        }
    }).then(function (r) {
        if (!r.isConfirmed) return;
        adminPost('/Admin/AddUserToHousehold', { parentUserId: parentUserId, username: r.value })
            .then(function () { adminHousehold(parentUserId); }).catch(function () { });
    });
}
function adminUpdateUserHousehold(parentUserId, childUserId, e) {
    var role = $(e).val();
    var permissions = role == 'editor' ? ['Edit'] : role == 'manager' ? ['Edit', 'Delete'] : [];
    adminPost('/Admin/ModifyUserHouseholdPermissions', { parentUserId: parentUserId, childUserId: childUserId, permissions: permissions })
        .then(function () { gbShowSaved(); }).catch(function () { adminHousehold(parentUserId); });
}
function adminRemoveUserFromHousehold(parentUserId, childUserId) {
    adminPost('/Admin/RemoveUserFromHousehold', { parentUserId: parentUserId, childUserId: childUserId })
        .then(function () { adminHousehold(parentUserId); }).catch(function () { });
}
function adminRevokeUserPassword(userId) {
    Swal.fire({ title: 'Single sign-on only?', text: 'Their password stops working; they sign in through single sign-on from now on.', showCancelButton: true, confirmButtonText: 'Remove the password' })
        .then(function (r) {
            if (!r.isConfirmed) return;
            adminPost('/Admin/RevokeUserPassword', { userId: userId }).then(function () { adminHousehold(userId); }).catch(function () { });
        });
}
function adminResetUserPassword(userId) {
    hideHouseholdModal();
    setTimeout(function () { $('#apPassword').focus(); }, 400);
}

/* ───────────── invites ───────────── */

function adminInvite() {
    var data = adminData();
    Swal.fire({
        title: 'Invite by link',
        html: `<p class="gb-admin-swal-text">They open the link, choose their own user name and password, and they're in. It works once, for this email address.</p>
               <input type="email" id="swInviteEmail" class="swal2-input" placeholder="Their email address" onkeydown="handleSwalEnter(event)">
               ${data.emailReady ? '<label class="gb-admin-swal-check"><input type="checkbox" class="form-check-input" id="swInviteSend" checked> Email it to them as well</label>' : '<p class="gb-admin-swal-text small">Email isn\'t set up on this server, so you\'ll get the link to send yourself.</p>'}`,
        confirmButtonText: 'Make the link',
        showCancelButton: true,
        focusConfirm: false,
        didOpen: function () { $('#swInviteEmail').focus(); },
        preConfirm: function () {
            var email = $('#swInviteEmail').val().trim();
            if (!email || email.indexOf('@') < 1) Swal.showValidationMessage('Enter their email address');
            return { email: email, send: $('#swInviteSend').is(':checked') };
        }
    }).then(function (r) {
        if (!r.isConfirmed) return;
        adminPost('/Admin/Invite', { email: r.value.email, send: r.value.send }).then(function (d) {
            adminRefresh();
            adminShowInvite(d);
        }).catch(function () { });
    });
}
function adminInviteAgain(email) {
    adminPost('/Admin/Invite', { email: email, send: true }).then(function (d) {
        if (d.emailed) successToast('Sent to ' + email); else if (d.warning) errorToast(d.warning);
    }).catch(function () { });
}
function adminShowInvite(d) {
    Swal.fire({
        title: d.emailed ? 'Invite sent' : 'Invite ready',
        html: `<p class="gb-admin-swal-text">${d.emailed ? 'An email with this link is on its way to ' + adminEsc(d.email) + '.' : 'Send this link to ' + adminEsc(d.email) + '.'} Once they've signed up, choose the cars they see under People.</p>
               ${d.warning ? '<p class="gb-admin-swal-text text-warning">' + adminEsc(d.warning) + '</p>' : ''}
               <div class="gb-admin-linkbox"><code>${adminEsc(d.link)}</code></div>
               <div class="gb-admin-handoff-actions">
                 <button type="button" class="btn btn-sm btn-secondary" id="swInviteCopy"><i class="bi bi-clipboard"></i>Copy link</button>
                 ${navigator.share ? '<button type="button" class="btn btn-sm btn-secondary" id="swInviteShare"><i class="bi bi-share"></i>Share</button>' : ''}
               </div>`,
        confirmButtonText: 'Done',
        didOpen: function () {
            $('#swInviteCopy').on('click', function () { adminCopy(d.link, this); });
            $('#swInviteShare').on('click', function () { adminShare('Join Glovebox', 'Your invite to Glovebox:', d.link); });
        }
    });
}
function adminCancelInvite(tokenId) {
    adminPost('/Admin/DeleteToken?tokenId=' + encodeURIComponent(tokenId), {}).then(function () { adminRefresh(); }).catch(function () { });
}

/* ───────────── phones and keys ───────────── */

/* A sign-in code for a phone, for yourself (userId -1 as the owner) or someone else: scanned by the app, or tapped on the phone itself. */
function adminLinkPhone(userId, name) {
    var forOther = name != null;
    var wasOpen = $('#adminPersonModal').hasClass('show');
    if (wasOpen) bootstrap.Modal.getOrCreateInstance(document.getElementById('adminPersonModal')).hide();
    Swal.fire({
        title: forOther ? `Link ${adminEsc(name)}'s phone` : 'Link a phone',
        html: `<p class="gb-admin-swal-text">Name the phone, so you can tell it apart here and remove it if it's ever lost.</p>`,
        input: 'text',
        inputPlaceholder: forOther ? `${name}'s iPhone` : 'My phone',
        inputAttributes: { maxlength: 40 },
        confirmButtonText: 'Show the code',
        showCancelButton: true,
        inputValidator: function (v) { return v && v.trim().length ? null : 'Give the phone a name'; }
    }).then(function (r) {
        if (!r.isConfirmed) { if (wasOpen) adminReopenPerson(); return; }
        adminPost('/Admin/LinkPhoneFor', { userId: userId, device: r.value.trim() }).then(function (d) {
            adminRefresh();
            var phone = /Android|iPhone|iPad|iPod/i.test(navigator.userAgent);
            Swal.fire({
                title: 'Scan it with the Glovebox app',
                html: `<div class="qr-container">${adminQr(d.link)}</div>
                       <ol class="gb-admin-swal-steps">
                         <li>Install Glovebox on the phone: the APK from the GitHub release on Android, TestFlight on iPhone.</li>
                         <li>Open it and tap <b>Scan a code</b>.</li>
                         <li>Point the camera here. It signs in${forOther ? ' as ' + adminEsc(name) : ''} and syncs straight away.</li>
                       </ol>
                       ${phone ? '<a class="btn btn-primary w-100 mb-2" href="' + adminAttr(d.link) + '"><i class="bi bi-box-arrow-up-right"></i>Open in the Glovebox app on this phone</a>' : ''}
                       <div class="gb-admin-handoff-actions"><button type="button" class="btn btn-sm btn-ghost" id="swLinkCopy"><i class="bi bi-clipboard"></i>Copy the code as text</button></div>
                       <p class="gb-admin-swal-text small">Shown once. Anyone with it can use Glovebox${forOther ? ' as ' + adminEsc(name) : ' as you'}, so don't share it.</p>`,
                confirmButtonText: 'Done',
                didOpen: function () { $('#swLinkCopy').on('click', function () { adminCopy(d.link, this); }); }
            }).then(function () { if (wasOpen) adminReopenPerson(); });
        }).catch(function () { if (wasOpen) adminReopenPerson(); });
    });
}
function adminReopenPerson() {
    if (gbAdmin.person) bootstrap.Modal.getOrCreateInstance(document.getElementById('adminPersonModal')).show();
}

function adminAddKey() {
    Swal.fire({
        title: 'Make a key',
        html: `<p class="gb-admin-swal-text">For an integration such as Home Assistant or a script: it sends the key in the x-api-key header. It acts as you.</p>
               <input type="text" id="swKeyName" class="swal2-input" placeholder="What uses it, like Home Assistant" maxlength="60">
               <select id="swKeyAccess" class="swal2-select">
                 <option value="viewer">Viewer: can read</option>
                 <option value="editor" selected>Editor: can read and add</option>
                 <option value="manager">Manager: can read, add and delete</option>
               </select>`,
        confirmButtonText: 'Make the key',
        showCancelButton: true,
        focusConfirm: false,
        preConfirm: function () {
            var name = $('#swKeyName').val().trim();
            if (!name) Swal.showValidationMessage('Name the key after what uses it');
            return { name: name, access: $('#swKeyAccess').val() };
        }
    }).then(function (r) {
        if (!r.isConfirmed) return;
        adminPost('/Admin/AddKey', r.value).then(function (d) {
            adminRefresh();
            Swal.fire({
                icon: 'success',
                title: 'Key made',
                html: `<p class="gb-admin-swal-text">Copy it now: it isn't shown again.</p><div class="gb-admin-linkbox"><code>${adminEsc(d.key)}</code></div>
                       <div class="gb-admin-handoff-actions"><button type="button" class="btn btn-sm btn-secondary" id="swKeyCopy"><i class="bi bi-clipboard"></i>Copy</button></div>`,
                confirmButtonText: 'Done',
                didOpen: function () { $('#swKeyCopy').on('click', function () { adminCopy(d.key, this); }); }
            });
        }).catch(function () { });
    });
}

$(document).on('click', '[data-revoke-key]', function () {
    adminRevokeKey(parseInt($(this).attr('data-revoke-key'), 10), $(this).attr('data-name'), $(this).attr('data-kind'));
});
function adminRevokeKey(keyId, name, kind) {
    var what = kind == 'phone' ? 'The phone is signed out at its next sync. Sign it in again any time.'
        : kind == 'canary' ? 'The device stops reaching Glovebox until it is set up again from the app.'
        : 'Whatever uses it stops working.';
    Swal.fire({ title: `Remove ${adminEsc(name)}?`, text: what, showCancelButton: true, confirmButtonText: 'Remove', confirmButtonColor: '#dc3545' })
        .then(function (r) {
            if (!r.isConfirmed) return;
            adminPost('/Admin/RevokeKey', { keyId: keyId }).then(function () { successToast('Removed'); adminRefresh(); }).catch(function () { });
        });
}
function adminRevokeCanaryKey(vehicleId, keyId, name) {
    Swal.fire({
        title: 'Remove its key?',
        text: `CANary in the ${name} stops reaching Glovebox until it's set up again from the Glovebox app. Its drives wait on the device meanwhile.`,
        showCancelButton: true, confirmButtonText: 'Remove the key', confirmButtonColor: '#dc3545'
    }).then(function (r) {
        if (!r.isConfirmed) return;
        adminPost('/Admin/RevokeCanaryKey', { vehicleId: vehicleId, keyId: keyId }).then(function () { successToast('Key removed'); adminRefresh(); }).catch(function () { });
    });
}

/* ───────────── CANary ───────────── */

/* the name drives with this phone get; emptied, the sign-in's own comes back */
function adminNamePhone(input) {
    gbApi('POST', '/api/app/canary/phones', { phone: input.dataset.phone, driver: input.value })
        .done(function (d) { input.value = d.driver; gbShowSaved(); })
        .fail(function (x) { errorToast(gbApiError(x)); adminRefresh(); });
}
function adminMineAfterAll(button) {
    button.disabled = true;
    gbApi('POST', '/api/app/canary/cars/mine', { key: button.dataset.key })
        .done(function () { gbShowSaved('Kept again from the next check-in on'); })
        .fail(function (x) { errorToast(gbApiError(x)); }).always(adminRefresh);
}

function adminSetCanary(input) {
    var wanted = input.checked;
    input.disabled = true;
    adminPost('/Canary/SetEnabled', { enabled: wanted }).then(function () {
        gbShowSaved(wanted ? 'CANary is on' : 'CANary is off');
        adminRefresh();
    }).catch(function () { input.checked = !wanted; }).finally(function () { input.disabled = false; });
}

/* ───────────── sign-in ───────────── */

function adminSetSignIn(input) {
    if (input.checked) {
        input.checked = false;
        adminTurnOnSignIn();
        return;
    }
    input.checked = true;
    Swal.fire({
        title: 'Turn off sign-in?',
        text: 'Anyone who can reach this server gets in, with full control. People\'s accounts, phones and keys are kept for when you turn it back on.',
        showCancelButton: true,
        confirmButtonText: 'Turn it off',
        confirmButtonColor: '#dc3545'
    }).then(function (r) {
        if (!r.isConfirmed) return;
        $.post('/Login/DestroyLoginCreds', function (ok) {
            if (ok) window.location.href = '/Admin#signin'; else errorToast(genericErrorMessage());
        }).fail(function () { errorToast(genericErrorMessage()); });
    });
}
function adminCredentialsDialog(title, intro, confirm) {
    return Swal.fire({
        title: title,
        html: `<p class="gb-admin-swal-text">${intro}</p>
               <input type="text" id="swOwnerName" class="swal2-input" placeholder="User name" autocomplete="username" autocapitalize="none" spellcheck="false">
               <input type="password" id="swOwnerPassword" class="swal2-input" placeholder="Password" autocomplete="new-password">
               <input type="password" id="swOwnerPassword2" class="swal2-input" placeholder="Password again" autocomplete="new-password" onkeydown="handleSwalEnter(event)">`,
        confirmButtonText: confirm,
        showCancelButton: true,
        focusConfirm: false,
        preConfirm: function () {
            var name = $('#swOwnerName').val().trim();
            var password = $('#swOwnerPassword').val();
            if (!name || !password) { Swal.showValidationMessage('Enter a user name and a password'); return false; }
            if (password.length < 8) { Swal.showValidationMessage('Use 8 characters or more'); return false; }
            if (password != $('#swOwnerPassword2').val()) { Swal.showValidationMessage('The passwords don\'t match'); return false; }
            return { userName: name, password: password };
        }
    });
}
function adminTurnOnSignIn() {
    adminCredentialsDialog('Turn on sign-in', 'First, the owner account: it can do everything, so give it a strong password. Then add your family under People.', 'Turn on sign-in')
        .then(function (r) {
            if (!r.isConfirmed) return;
            $.post('/Login/CreateLoginCreds', r.value, function (ok) {
                if (ok) {
                    successToast('Sign-in is on. Sign in with the owner account.');
                    setTimeout(function () { window.location.href = '/Login?redirectURL=' + encodeURIComponent('/Admin#people'); }, 700);
                } else {
                    errorToast(genericErrorMessage());
                }
            }).fail(function () { errorToast(genericErrorMessage()); });
        });
}
function adminOwnerAccount() {
    adminCredentialsDialog('Change the owner account', 'A new user name and password for the owner account. You\'ll sign in again with them; phones stay signed in.', 'Save and sign in again')
        .then(function (r) {
            if (!r.isConfirmed) return;
            $.post('/Login/CreateLoginCreds', r.value, function (ok) {
                if (ok) {
                    successToast('Saved. Sign in with the new details.');
                    setTimeout(gbLogOut, 700);
                } else {
                    errorToast(genericErrorMessage());
                }
            }).fail(function () { errorToast(genericErrorMessage()); });
        });
}
function adminSetRegistration(mode) {
    adminPost('/Admin/Registration', { mode: mode }).then(function () { gbShowSaved(); adminRefresh(); })
        .catch(function () { adminRefresh(); });
}

/* ───────────── the server ───────────── */

function adminSaveServerAddress() {
    var value = $('#adminServerAddress').val().trim();
    adminPost('/Admin/ServerAddress', { address: value }).then(function (d) {
        gbShowSaved();
        var label = d.source == 'setting' ? 'In use:' : d.source == 'container' ? 'Set by the container\'s LUBELOGGER_DOMAIN variable:' : 'Not set, so each phone gets the address its page was opened with:';
        $('#adminServerAddressNow').html(adminEsc(label) + ' <code>' + adminEsc(d.address) + '</code>');
        if (d.source == 'setting') $('#adminServerAddress').val(d.address);
        $('#adminServerAddressProblem').remove();
        if (d.problem) {
            $('#adminServerAddressNow').after('<div class="gb-callout warn" id="adminServerAddressProblem"><i class="bi bi-exclamation-triangle"></i><span>' + adminEsc(d.problem) + '</span></div>');
        }
        /* the settings file is read again within a second or two */
        setTimeout(adminRefresh, 1500);
    }).catch(function () { });
}

/* ───────────── help and diagnostics ───────────── */

function adminSetDebug(input) {
    var wanted = input.checked;
    input.disabled = true;
    adminPost('/Admin/Debug/Set', { on: wanted }).then(function () {
        gbShowSaved(wanted ? 'Debug mode is on' : 'Debug mode is off');
        adminRefresh();
    }).catch(function () { input.checked = !wanted; }).finally(function () { input.disabled = false; });
}
function adminCopySummary(btn) {
    $.get('/Admin/Debug/Summary', function (text) { adminCopy(text, btn); }, 'text').fail(function () { errorToast(genericErrorMessage()); });
}
function adminClearDebug() {
    Swal.fire({ title: 'Delete what was recorded?', text: 'Debug mode itself stays as it is.', showCancelButton: true, confirmButtonText: 'Delete', cancelButtonText: 'Keep', confirmButtonColor: '#c0392b' })
        .then(function (r) { if (r.isConfirmed) adminPost('/Admin/Debug/Clear').then(function () { gbShowSaved('Deleted'); adminRefresh(); }).catch(function () { }); });
}
function adminDeletePhoneReport(id) {
    adminPost('/Admin/Debug/DeletePhoneReport', { id: id }).then(function () { gbShowSaved('Deleted'); adminRefresh(); }).catch(function () { adminRefresh(); });
}
