// ========================================
// WebMail — Frontend Application
// ========================================

const API_BASE = '';
let currentUser = null;
let currentEmails = [];
let currentEmailId = null;

// ========== Initialization ==========

document.addEventListener('DOMContentLoaded', () => {
    // Check if already logged in
    const saved = sessionStorage.getItem('webmail_user');
    if (saved) {
        currentUser = saved;
        showApp();
    }

    // Event listeners
    document.getElementById('login-form').addEventListener('submit', handleLogin);
    document.getElementById('btn-compose').addEventListener('click', showCompose);
    document.getElementById('btn-refresh').addEventListener('click', loadInbox);
    document.getElementById('btn-back').addEventListener('click', showInbox);
    document.getElementById('btn-compose-back').addEventListener('click', showInbox);
    document.getElementById('btn-delete-email').addEventListener('click', handleDelete);
    document.getElementById('btn-logout').addEventListener('click', handleLogout);
    document.getElementById('compose-form').addEventListener('submit', handleSend);
    document.getElementById('nav-inbox').addEventListener('click', (e) => { e.preventDefault(); showInbox(); });
});

// ========== Authentication ==========

async function handleLogin(e) {
    e.preventDefault();
    const username = document.getElementById('login-username').value.trim();
    if (!username) return;

    const loginBtn = document.getElementById('login-btn');
    loginBtn.disabled = true;
    loginBtn.querySelector('span').textContent = 'Connexion...';

    try {
        const res = await fetch(API_BASE + '/api/login', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ username })
        });
        const data = await res.json();
        if (data.success) {
            currentUser = username;
            sessionStorage.setItem('webmail_user', username);
            showApp();
            if (data.created) {
                showToast('Nouveau compte créé pour ' + username, 'info');
            }
        } else {
            showError(data.error || 'Échec de la connexion');
        }
    } catch (err) {
        showError('Impossible de se connecter au serveur');
    } finally {
        loginBtn.disabled = false;
        loginBtn.querySelector('span').textContent = 'Se connecter';
    }
}

function handleLogout() {
    currentUser = null;
    sessionStorage.removeItem('webmail_user');
    document.getElementById('login-screen').classList.add('active');
    document.getElementById('app-screen').classList.remove('active');
    document.getElementById('login-username').value = '';
}

function showError(msg) {
    const el = document.getElementById('login-error');
    el.textContent = msg;
    el.style.display = 'block';
    setTimeout(() => { el.style.display = 'none'; }, 4000);
}

// ========== App Layout ==========

function showApp() {
    document.getElementById('login-screen').classList.remove('active');
    document.getElementById('app-screen').classList.add('active');

    // Update user info
    document.getElementById('user-name').textContent = currentUser;
    document.getElementById('user-avatar').textContent = currentUser.charAt(0).toUpperCase();
    document.getElementById('compose-from').value = currentUser + '@example.com';

    loadInbox();
}

// ========== View Management ==========

function showView(viewId) {
    document.querySelectorAll('.view').forEach(v => v.classList.remove('active'));
    document.getElementById(viewId).classList.add('active');
}

function showInbox() {
    showView('view-inbox');
    loadInbox();
}

function showCompose() {
    showView('view-compose');
    document.getElementById('compose-to').value = '';
    document.getElementById('compose-subject').value = '';
    document.getElementById('compose-body').value = '';
    document.getElementById('compose-status').style.display = 'none';
    document.getElementById('compose-to').focus();
}

// ========== Inbox ==========

async function loadInbox() {
    const listEl = document.getElementById('email-list');
    listEl.innerHTML = '<div class="loading"><div class="spinner"></div></div>';

    try {
        const res = await fetch(API_BASE + '/api/inbox?user=' + encodeURIComponent(currentUser));
        const emails = await res.json();
        currentEmails = emails;

        document.getElementById('inbox-count').textContent = emails.length;

        if (emails.length === 0) {
            listEl.innerHTML = `
                <div class="empty-state">
                    <svg width="64" height="64" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1">
                        <rect x="3" y="3" width="18" height="18" rx="2"/>
                        <path d="M3 12h7l2 3h4l2-3h4"/>
                    </svg>
                    <p>Aucun email dans votre boîte de réception</p>
                </div>`;
            return;
        }

        listEl.innerHTML = '';
        emails.forEach(email => {
            const item = document.createElement('div');
            item.className = 'email-item';
            item.onclick = () => openEmail(email.id);

            const avatarColor = getAvatarColor(email.from);
            const initial = getInitial(email.from);
            const shortDate = formatDate(email.date);

            item.innerHTML = `
                <div class="avatar" style="background:${avatarColor}">${initial}</div>
                <div class="email-content">
                    <div class="email-header-row">
                        <span class="sender">${escapeHtml(email.from)}</span>
                        <span class="date">${shortDate}</span>
                    </div>
                    <div class="subject">${escapeHtml(email.subject)}</div>
                </div>`;
            listEl.appendChild(item);
        });
    } catch (err) {
        listEl.innerHTML = '<div class="empty-state"><p>Erreur de chargement</p></div>';
        showToast('Erreur: ' + err.message, 'error');
    }
}

// ========== Email Detail ==========

async function openEmail(emailId) {
    showView('view-email');
    currentEmailId = emailId;
    const detailEl = document.getElementById('email-detail');
    detailEl.innerHTML = '<div class="loading"><div class="spinner"></div></div>';

    try {
        const res = await fetch(API_BASE + '/api/email?user=' + encodeURIComponent(currentUser) + '&id=' + encodeURIComponent(emailId));
        const email = await res.json();

        if (email.error) {
            detailEl.innerHTML = '<div class="empty-state"><p>' + escapeHtml(email.error) + '</p></div>';
            return;
        }

        const avatarColor = getAvatarColor(email.from);
        const initial = getInitial(email.from);

        detailEl.innerHTML = `
            <h1 class="email-subject">${escapeHtml(email.subject)}</h1>
            <div class="email-meta">
                <div class="meta-avatar" style="background:${avatarColor}">${initial}</div>
                <div class="meta-info">
                    <div class="meta-from">${escapeHtml(email.from)}</div>
                    <div class="meta-to">À: ${escapeHtml(email.to)}</div>
                    <div class="meta-date">${escapeHtml(email.date)}</div>
                </div>
            </div>
            <div class="email-body">${escapeHtml(email.body)}</div>`;
    } catch (err) {
        detailEl.innerHTML = '<div class="empty-state"><p>Erreur de chargement</p></div>';
    }
}

// ========== Delete ==========

async function handleDelete() {
    if (!currentEmailId) return;
    if (!confirm('Supprimer cet email ?')) return;

    try {
        const res = await fetch(API_BASE + '/api/delete?user=' + encodeURIComponent(currentUser) + '&id=' + encodeURIComponent(currentEmailId), {
            method: 'DELETE'
        });
        const data = await res.json();
        if (data.success) {
            showToast('Email supprimé', 'success');
            showInbox();
        } else {
            showToast(data.error || 'Erreur de suppression', 'error');
        }
    } catch (err) {
        showToast('Erreur: ' + err.message, 'error');
    }
}

// ========== Send Email ==========

async function handleSend(e) {
    e.preventDefault();
    const statusEl = document.getElementById('compose-status');
    const sendBtn = document.getElementById('btn-send');

    const from = document.getElementById('compose-from').value;
    const to = document.getElementById('compose-to').value.trim();
    const subject = document.getElementById('compose-subject').value.trim();
    const body = document.getElementById('compose-body').value;

    if (!to || !body) {
        statusEl.className = 'compose-status error';
        statusEl.textContent = 'Veuillez remplir les champs obligatoires';
        statusEl.style.display = 'block';
        return;
    }

    sendBtn.disabled = true;
    sendBtn.querySelector('span').textContent = 'Envoi...';

    try {
        const res = await fetch(API_BASE + '/api/send', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ from, to, subject, body })
        });
        const data = await res.json();

        if (data.success) {
            statusEl.className = 'compose-status success';
            statusEl.textContent = 'Email envoyé avec succès !';
            statusEl.style.display = 'block';
            showToast('Email envoyé !', 'success');
            setTimeout(() => showInbox(), 1500);
        } else {
            statusEl.className = 'compose-status error';
            statusEl.textContent = data.error || 'Échec de l\'envoi';
            statusEl.style.display = 'block';
        }
    } catch (err) {
        statusEl.className = 'compose-status error';
        statusEl.textContent = 'Impossible de se connecter au serveur SMTP';
        statusEl.style.display = 'block';
    } finally {
        sendBtn.disabled = false;
        sendBtn.querySelector('span').textContent = 'Envoyer';
    }
}

// ========== Utilities ==========

function escapeHtml(str) {
    if (!str) return '';
    const div = document.createElement('div');
    div.textContent = str;
    return div.innerHTML;
}

function getAvatarColor(email) {
    const colors = [
        'linear-gradient(135deg, #6366f1, #8b5cf6)',
        'linear-gradient(135deg, #ec4899, #f43f5e)',
        'linear-gradient(135deg, #06b6d4, #3b82f6)',
        'linear-gradient(135deg, #22c55e, #10b981)',
        'linear-gradient(135deg, #f97316, #eab308)',
        'linear-gradient(135deg, #8b5cf6, #ec4899)',
        'linear-gradient(135deg, #14b8a6, #06b6d4)',
    ];
    let hash = 0;
    const s = email || '';
    for (let i = 0; i < s.length; i++) {
        hash = s.charCodeAt(i) + ((hash << 5) - hash);
    }
    return colors[Math.abs(hash) % colors.length];
}

function getInitial(email) {
    if (!email) return '?';
    return email.charAt(0).toUpperCase();
}

function formatDate(dateStr) {
    if (!dateStr) return '';
    try {
        const d = new Date(dateStr);
        if (isNaN(d.getTime())) return dateStr.substring(0, 16);
        const now = new Date();
        const diff = now - d;
        if (diff < 86400000) {
            return d.toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' });
        }
        if (diff < 604800000) {
            return d.toLocaleDateString('fr-FR', { weekday: 'short' });
        }
        return d.toLocaleDateString('fr-FR', { day: 'numeric', month: 'short' });
    } catch {
        return dateStr.substring(0, 16);
    }
}

function showToast(message, type = 'info') {
    const toast = document.getElementById('toast');
    toast.textContent = message;
    toast.className = 'toast ' + type;
    setTimeout(() => toast.classList.add('visible'), 10);
    setTimeout(() => toast.classList.remove('visible'), 3500);
}
