/* ===========================================================
   app.js
   All frontend logic lives here. This file talks to the Java
   backend using the Fetch API over plain HTTP endpoints:
     GET  /api/videos   -> list of all videos (JSON)
     POST /api/upload   -> upload a new video (multipart form)
     GET  /stream/<file> -> the actual video bytes (supports
                             HTTP range requests for seeking)
   =========================================================== */

const COLORS = ['#ff4d4d', '#4d79ff', '#4dff88', '#ffcc4d', '#a64dff', '#ff4dae'];

// Deterministic color + initial for a video with no thumbnail image
function placeholderStyle(title) {
  const idx = title.charCodeAt(0) % COLORS.length;
  return { color: COLORS[idx], initial: title.charAt(0).toUpperCase() };
}

function timeAgo(timestamp) {
  const diffMs = Date.now() - Number(timestamp);
  const mins = Math.floor(diffMs / 60000);
  if (mins < 1) return 'just now';
  if (mins < 60) return mins + ' min ago';
  const hrs = Math.floor(mins / 60);
  if (hrs < 24) return hrs + ' hr ago';
  const days = Math.floor(hrs / 24);
  return days + ' day(s) ago';
}

// ---------- Home page: fetch + render the video grid ----------
async function loadVideoGrid(filterText) {
  const grid = document.getElementById('videoGrid');
  const emptyMsg = document.getElementById('emptyMsg');
  if (!grid) return;

  try {
    const res = await fetch('/api/videos');
    let videos = await res.json();

    if (filterText) {
      const q = filterText.toLowerCase();
      videos = videos.filter(v => v.title.toLowerCase().includes(q));
    }

    grid.innerHTML = '';

    if (videos.length === 0) {
      emptyMsg.style.display = 'block';
      return;
    }
    emptyMsg.style.display = 'none';

    videos.forEach(v => {
      const style = placeholderStyle(v.title);
      const card = document.createElement('div');
      card.className = 'video-card';
      card.innerHTML = `
        <div class="thumb" style="background:${style.color}">${style.initial}</div>
        <div class="card-info">
          <div class="card-title">${v.title}</div>
          <div class="card-meta">${timeAgo(v.uploadDate)}</div>
        </div>`;
      card.onclick = () => window.location.href = `watch.html?id=${v.id}`;
      grid.appendChild(card);
    });
  } catch (err) {
    console.error('Failed to load videos:', err);
    grid.innerHTML = '<p class="empty-msg">Could not reach server. Is VideoStreamServer.java running?</p>';
  }
}

// ---------- Watch page: load selected video + recommendations ----------
async function loadWatchPage() {
  const params = new URLSearchParams(window.location.search);
  const id = params.get('id');

  const res = await fetch('/api/videos');
  const videos = await res.json();

  const current = videos.find(v => v.id === id);
  if (!current) {
    document.getElementById('videoTitle').textContent = 'Video not found';
    return;
  }

  // Set up the <video> element to stream from the backend.
  // The browser automatically sends Range headers when the user
  // seeks, and VideoStreamServer.java responds with 206 Partial
  // Content so playback doesn't require downloading the full file.
  const player = document.getElementById('player');
  player.src = `/stream/${current.filename}`;

  document.getElementById('videoTitle').textContent = current.title;
  document.getElementById('videoMeta').textContent = `Uploaded ${timeAgo(current.uploadDate)}`;
  document.getElementById('videoDesc').textContent = current.description || 'No description provided.';
  document.title = `${current.title} - StreamHub`;

  const recList = document.getElementById('recommendList');
  recList.innerHTML = '';
  videos.filter(v => v.id !== id).forEach(v => {
    const style = placeholderStyle(v.title);
    const item = document.createElement('div');
    item.className = 'recommend-item';
    item.innerHTML = `
      <div class="thumb" style="background:${style.color}">${style.initial}</div>
      <div class="card-info">
        <div class="card-title">${v.title}</div>
        <div class="card-meta">${timeAgo(v.uploadDate)}</div>
      </div>`;
    item.onclick = () => window.location.href = `watch.html?id=${v.id}`;
    recList.appendChild(item);
  });
}

// ---------- Upload page: send form data to backend ----------
async function handleUpload(e) {
  e.preventDefault();

  const title = document.getElementById('title').value.trim();
  const description = document.getElementById('description').value.trim();
  const fileInput = document.getElementById('videoFile');
  const statusEl = document.getElementById('uploadStatus');

  if (!fileInput.files.length) {
    statusEl.textContent = 'Please choose a video file.';
    return;
  }

  const formData = new FormData();
  formData.append('title', title);
  formData.append('description', description);
  formData.append('video', fileInput.files[0]);

  statusEl.style.color = '#4dff88';
  statusEl.textContent = 'Uploading...';

  try {
    const res = await fetch('/api/upload', {
      method: 'POST',
      body: formData // browser sets the multipart/form-data boundary automatically
    });

    if (!res.ok) throw new Error('Upload failed with status ' + res.status);

    statusEl.textContent = 'Upload successful! Redirecting...';
    setTimeout(() => window.location.href = 'index.html', 800);
  } catch (err) {
    statusEl.style.color = '#ff6666';
    statusEl.textContent = 'Error: ' + err.message;
  }
}
