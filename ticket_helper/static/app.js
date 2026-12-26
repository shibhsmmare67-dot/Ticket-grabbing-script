"use strict";

const $ = (id) => document.getElementById(id);

/** 建一个元素。文字一律当纯文本插入，不拼 HTML。 */
function el(tag, props = {}, ...children) {
  const node = document.createElement(tag);
  for (const [key, value] of Object.entries(props)) {
    if (key === "role" || key.startsWith("aria-")) node.setAttribute(key, value);
    else node[key] = value;
  }
  node.append(...children.filter((child) => child !== null && child !== ""));
  return node;
}

/* ---- 与本地程序通信 ---- */

const GONE = "本地程序没有响应，请确认启动它的窗口还开着";

let state = null;
let skew = 0; // 校准后的时间比本机时钟快多少秒
const now = () => Date.now() / 1000 + skew;

async function post(path, body = {}) {
  let response;
  try {
    response = await fetch(path, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
  } catch {
    throw new Error(GONE);
  }
  if (!response.ok) throw new Error((await response.json()).error);
}

/** 执行一个操作，出错就把原因显示在指定的位置。 */
async function attempt(errorId, action) {
  const box = $(errorId);
  box.hidden = true;
  try {
    await action();
  } catch (error) {
    box.textContent = error.message;
    box.hidden = false;
  }
}

const stream = new EventSource("/api/events");
stream.addEventListener("state", (event) => {
  const first = state === null;
  state = JSON.parse(event.data);
  skew = state.now - Date.now() / 1000;
  if (first) fillForms();
  render();
});
stream.addEventListener("notice", (event) => announce(JSON.parse(event.data)));
stream.addEventListener("error", () => {
  $("clock-note").textContent = GONE;
  $("clock-note").className = "lost";
});

/* ---- 时间与日历，一律按北京时间 ---- */

const DAY = 86400;
const ZONE = { timeZone: "Asia/Shanghai" };
const clockFormat = new Intl.DateTimeFormat("zh-CN", { ...ZONE, timeStyle: "medium", hourCycle: "h23" });
const dateFormat = new Intl.DateTimeFormat("en-CA", { ...ZONE, dateStyle: "short" });
const stampFormat = new Intl.DateTimeFormat("zh-CN", {
  ...ZONE, month: "long", day: "numeric", hour: "2-digit", minute: "2-digit", hourCycle: "h23",
});

const CALENDAR_WEEKS = 9;

// 日期每年变动的节日。不能用浏览器自带的农历换算：它把 2027 年春节算晚了一天。
const MOVING_FESTIVALS = {
  春节: ["2027-02-06", "2028-01-26", "2029-02-13", "2030-02-03", "2031-01-23"],
  清明: ["2027-04-05", "2028-04-04", "2029-04-04", "2030-04-05", "2031-04-05"],
  端午: ["2027-06-09", "2028-05-28", "2029-06-16", "2030-06-05", "2031-06-24"],
  中秋: ["2027-09-15", "2028-10-03", "2029-09-22", "2030-09-12", "2031-10-01"],
};
const FIXED_FESTIVALS = { "01-01": "元旦", "05-01": "劳动节", "10-01": "国庆" };

const today = () => dateFormat.format(now() * 1000);
/** "2027-02-05" 往后数 n 天。 */
const shift = (day, n) => new Date(Date.parse(`${day}T12:00Z`) + n * DAY * 1000).toISOString().slice(0, 10);

function festival(day) {
  if (MOVING_FESTIVALS.春节.includes(shift(day, 1))) return "除夕";
  const moving = Object.keys(MOVING_FESTIVALS).find((name) => MOVING_FESTIVALS[name].includes(day));
  return moving || FIXED_FESTIVALS[day.slice(5)] || "";
}

function countdown(seconds) {
  const left = Math.max(0, Math.ceil(seconds));
  const pad = (n) => String(n).padStart(2, "0");
  const clock = [Math.floor(left / 3600) % 24, Math.floor(left / 60) % 60, left % 60].map(pad).join(":");
  return left >= DAY ? `${Math.floor(left / DAY)} 天 ${clock}` : clock;
}

/* ---- 行程表单 ---- */

const chosen = new Set(); // 选中的乘车日期

/** 车站输入框：边输边搜，方向键和回车可选。 */
function stationPicker(id) {
  const input = $(id);
  const list = $(`${id}-list`);
  const pinyin = input.parentElement.querySelector(".pinyin");
  let station = null;
  let options = [];
  let active = 0;
  let latest = 0;

  function show(next) {
    station = next;
    input.value = next ? next.name : "";
    pinyin.textContent = next ? next.pinyin : "";
  }

  function close() {
    list.hidden = true;
    input.setAttribute("aria-expanded", "false");
    input.removeAttribute("aria-activedescendant");
  }

  function pick(next) {
    show(next);
    close();
    saveTrip();
  }

  function paint() {
    list.replaceChildren(...options.map((option, index) => {
      const item = el("li", { role: "option", id: `${id}-${index}`, "aria-selected": index === active },
        option.name, el("span", { textContent: option.city === option.name ? option.pinyin : option.city }));
      item.addEventListener("pointerdown", (event) => {
        event.preventDefault(); // 不让输入框先失去焦点
        pick(option);
      });
      return item;
    }));
    list.hidden = options.length === 0;
    input.setAttribute("aria-expanded", String(!list.hidden));
    if (!list.hidden) input.setAttribute("aria-activedescendant", `${id}-${active}`);
  }

  async function search() {
    const turn = ++latest;
    const response = await fetch(`/api/stations?q=${encodeURIComponent(input.value)}`).catch(() => null);
    const found = response?.ok ? await response.json() : [];
    if (turn !== latest) return false; // 又输入了新内容，这次结果作废
    options = found;
    active = 0;
    return true;
  }

  input.addEventListener("input", async () => { if (await search()) paint(); });
  input.addEventListener("focus", () => input.select());
  input.addEventListener("keydown", (event) => {
    if (event.key === "Enter") event.preventDefault();
    if (list.hidden) return;
    const step = { ArrowDown: 1, ArrowUp: -1 }[event.key];
    if (step) {
      event.preventDefault();
      active = (active + step + options.length) % options.length;
      paint();
      $(`${id}-${active}`).scrollIntoView({ block: "nearest" });
    } else if (event.key === "Enter") {
      pick(options[active]);
    } else if (event.key === "Escape") {
      close();
    }
  });
  input.addEventListener("blur", async () => {
    close();
    const text = input.value.trim().replace(/站$/, "");
    if (text === (station?.name ?? "")) return;
    if (!text) return pick(null);
    if (!(await search())) return;
    const exact = options.find((option) => option.name === text);
    if (exact) pick(exact);
    else show(station); // 没有这个站，恢复成原来的
  });

  return { show, get value() { return station; } };
}

const origin = stationPicker("from");
const dest = stationPicker("to");

$("swap").addEventListener("click", () => {
  const [a, b] = [origin.value, dest.value];
  origin.show(b);
  dest.show(a);
  saveTrip();
});

function paintCalendar() {
  const first = today();
  const weekday = (new Date(`${first}T12:00Z`).getUTCDay() + 6) % 7; // 周一为 0
  const lastOnSale = shift(first, state.options.presale_days - 1);
  const cells = Array.from({ length: CALENDAR_WEEKS * 7 }, (_, index) => {
    const day = shift(first, index - weekday);
    const [, month, date] = day.split("-").map(Number);
    const name = festival(day);
    const later = day > lastOnSale;
    const label = name || (date === 1 || index === 0 ? `${month}月` : "");
    const cell = el("button", {
      type: "button",
      disabled: day < first,
      className: [later && "later", name && "festival"].filter(Boolean).join(" "),
      "aria-pressed": chosen.has(day),
      "aria-label": `${month}月${date}日${name}，${later ? "还没起售" : "在售"}`,
    }, String(date), label && el("small", { textContent: label }));
    cell.addEventListener("click", () => toggleDay(day));
    return cell;
  });
  const focused = [...$("days").children].indexOf(document.activeElement);
  $("days").replaceChildren(...cells);
  if (focused >= 0) cells[focused].focus();
}

function toggleDay(day) {
  attempt("form-error", () => {
    if (!chosen.delete(day)) {
      if (chosen.size >= state.options.max_dates) throw new Error(`乘车日期最多选 ${state.options.max_dates} 天`);
      chosen.add(day);
    }
    paintCalendar();
    saveTrip();
  });
}

function paintChips(id, options, selected) {
  $(id).replaceChildren(...options.map(([value, text]) =>
    el("label", {}, el("input", { type: "checkbox", value, checked: selected.includes(value) }), text)));
}

const checkedIn = (id) => [...$(id).querySelectorAll(":checked")].map((box) => box.value);

/** 用保存过的内容填好表单，只在打开页面时做一次，之后不覆盖用户正在改的内容。 */
function fillForms() {
  const { trip, settings, options } = state;
  origin.show(trip.from);
  dest.show(trip.to);
  trip.dates.filter((day) => day >= today()).forEach((day) => chosen.add(day));
  $("weekdays").replaceChildren(..."一二三四五六日".split("").map((name) => el("span", { textContent: name })));
  paintCalendar();
  paintChips("seats", options.seats.map((seat) => [seat, seat]), trip.seats);
  paintChips("kinds", Object.entries(options.kinds), trip.kinds);
  $("people").replaceChildren(...Array.from({ length: options.max_people }, (_, i) =>
    el("option", { value: i + 1, textContent: `${i + 1} 人` })));
  $("people").value = trip.people;
  $("interval").value = trip.interval;
  $("earliest").value = trip.earliest;
  $("latest").value = trip.latest;
  $("codes").value = trip.codes;
  $("same-city").checked = trip.same_city;
  $("sale-time").value = trip.sale_time;
  for (const channel of ["bark", "serverchan", "robot"]) $(channel).value = settings[channel];
  $("auto-open").checked = settings.auto_open;
  limitFilters();
}

function readTrip() {
  return {
    from: origin.value,
    to: dest.value,
    dates: [...chosen].sort(),
    seats: checkedIn("seats"),
    kinds: checkedIn("kinds"),
    codes: $("codes").value.trim(),
    earliest: $("earliest").value || "00:00",
    latest: $("latest").value || "23:59",
    people: Number($("people").value),
    same_city: $("same-city").checked,
    sale_time: $("sale-time").value,
    interval: Number($("interval").value),
  };
}

/** 指定了车次时，车型和时间段不起作用，直接置灰。 */
function limitFilters() {
  $("kinds-set").disabled = $("hours-set").disabled = $("codes").value.trim() !== "";
}

let saving = 0;
function saveTrip() {
  clearTimeout(saving);
  saving = setTimeout(() => attempt("form-error", () => post("/api/trip", readTrip())), 200);
}

$("trip").addEventListener("change", (event) => {
  if (event.target.getAttribute("role") !== "combobox") saveTrip(); // 车站选定后自己会保存
});
$("codes").addEventListener("input", limitFilters);
$("sale-time").addEventListener("change", saveTrip);
$("trip").addEventListener("submit", (event) => {
  event.preventDefault();
  clearTimeout(saving);
  allowNotifications();
  attempt("form-error", () => post("/api/start", readTrip()));
});
$("stop").addEventListener("click", () => attempt("form-error", () => post("/api/stop")));
$("station-error").querySelector("button").addEventListener("click", async (event) => {
  event.target.disabled = true;
  await attempt("form-error", () => post("/api/stations"));
  event.target.disabled = false;
});

/* ---- 显示 ---- */

const painted = {};
/** 数据没变就不重画，避免打断正在进行的点击和键盘操作。 */
function paintIfChanged(key, data, paint) {
  const text = JSON.stringify(data);
  if (painted[key] === text) return;
  painted[key] = text;
  paint();
}

function render() {
  const { clock, stations, monitor } = state;
  $("clock-note").className = "";
  $("clock-note").textContent = clock.source
    ? `北京时间，已校准（本机${Math.abs(clock.offset) < 0.05 ? "很准" : `${clock.offset > 0 ? "慢" : "快"} ${Math.abs(clock.offset).toFixed(1)} 秒`}）`
    : "北京时间，未能联网校准，以本机时钟为准";

  $("station-error").hidden = !stations.error;
  $("station-error").querySelector("span").textContent = stations.error && `车站表没有加载成功：${stations.error}`;

  const active = !["idle", "stopped"].includes(monitor.phase);
  $("start").textContent = active && monitor.outdated ? "按新条件重新监控" : "开始监控余票";
  $("start").hidden = active && !monitor.outdated;
  $("stop").hidden = !active;
  $("stop").textContent = $("start").hidden ? "停止监控" : "停止";

  paintIfChanged("board", [monitor.boards, boardDay], paintBoard);
  paintIfChanged("log", state.log, paintLog);
  paintIfChanged("push", state.settings, paintPushNote);
  tick();
}

/** 每秒几次：走时、倒计时。 */
function tick() {
  if (!state) return;
  setText($("clock"), clockFormat.format(now() * 1000));
  const onSale = state.plan.map((row) => (row.opens_at ? row.opens_at <= now() : row.sale_date < today()));
  paintIfChanged("plan", [state.plan, onSale], () => paintPlan(onSale));
  const others = state.reminders.filter((reminder) => reminder.kind === "other");
  paintIfChanged("others", others, () => paintOthers(others));
  paintIfChanged("hints", [saleTimes(), $("sale-time").value], paintSaleHints);
  for (const node of document.querySelectorAll("[data-until]")) {
    const left = node.dataset.until - now();
    setText(node, countdown(left));
    node.classList.toggle("soon", left < 600);
  }
  setText($("phase"), phaseText());
  $("sound").hidden = audio?.state === "running" || (state.monitor.phase === "idle" && !state.reminders.length);
  for (const reminder of state.reminders) {
    if (reminder.at - now() < 50) scheduleBeeps(reminder.at);
  }
}
setInterval(tick, 100);

function setText(node, text) {
  if (node.textContent !== text) node.textContent = text;
}

function phaseText() {
  const { phase, message, next_at } = state.monitor;
  const left = next_at ? Math.max(0, Math.ceil(next_at - now())) : 0;
  switch (phase) {
    case "running": return message || `监控中，${left} 秒后再查`;
    case "retrying": return `${message}，${left} 秒后重试`;
    case "waiting": return `${message}（${stampFormat.format(next_at * 1000)}）`;
    case "resting":
    case "stopped": return message;
    default: return "还没开始监控";
  }
}

const link = (url, text, className = "") =>
  el("a", { href: url, target: "_blank", rel: "noopener noreferrer", textContent: text, className });

function timer(until) {
  const node = el("span", { className: "count" });
  node.dataset.until = until;
  return node;
}

function paintPlan(onSale) {
  $("plan-empty").hidden = state.plan.length > 0;
  $("plan").replaceChildren(...state.plan.map((row, index) => {
    const start = row.opens_at ? stampFormat.format(row.opens_at * 1000) : row.sale_label;
    const what = el("div", { className: "what" },
      el("strong", { textContent: row.label }),
      el("span", { textContent: onSale[index]
        ? ["已起售", row.refund_days.length && `退票较多的日子：${row.refund_days.join("、")}`].filter(Boolean).join("。")
        : `${start} 起售` }));
    if (onSale[index]) return el("li", {}, what, el("span"), link(row.url, "去官网看", "button"));
    if (!row.opens_at) {
      return el("li", {}, what, el("span", { className: "count text", textContent: "填上起售时刻就能倒计时" }));
    }
    const button = el("button", { type: "button", textContent: row.reminder_id ? "取消提醒" : "到点提醒我" });
    button.addEventListener("click", () => {
      allowNotifications();
      attempt("form-error", () => row.reminder_id
        ? post("/api/forget", { id: row.reminder_id })
        : post("/api/remind-sale", { date: row.date }));
    });
    return el("li", {}, what, timer(row.opens_at), button);
  }));
}

/** 余票数据里带的各站起售时刻，供一键填入。 */
function saleTimes() {
  const times = {};
  for (const board of state.monitor.boards) {
    for (const row of board.rows) if (row.sale_time) times[row.from_name] = row.sale_time;
  }
  return times;
}

function paintSaleHints() {
  const current = $("sale-time").value;
  const buttons = Object.entries(saleTimes()).filter(([, time]) => time !== current).map(([name, time]) => {
    const button = el("button", { type: "button", textContent: `${name} ${time}` });
    button.addEventListener("click", () => {
      $("sale-time").value = time;
      saveTrip();
    });
    return button;
  });
  $("sale-hints").replaceChildren(...(buttons.length ? ["余票数据里写的是", ...buttons] : []));
}

let boardDay = "";

function paintBoard() {
  const { boards } = state.monitor;
  const board = boards.find(({ date }) => date === boardDay) || boards[0];
  $("tabs").hidden = boards.length < 2;
  $("tabs").replaceChildren(...boards.map((item) => {
    const count = item.rows.filter((row) => row.buyable.length).length;
    const tab = el("button", { type: "button", role: "tab", "aria-selected": item === board },
      item.label, " ", count ? el("b", { textContent: `${count} 趟有票` }) : "");
    tab.addEventListener("click", () => {
      boardDay = item.date;
      render();
    });
    return tab;
  }));

  if (!board) {
    $("board").replaceChildren(el("p", { className: "empty", textContent: "开始监控后，符合条件的车次会列在这里，有票的排在最前面。" }));
    return;
  }
  const wanted = board.rows.filter((row) => row.fits);
  const rows = [...wanted.filter((row) => row.buyable.length), ...wanted.filter((row) => !row.buyable.length)];
  const footer = el("footer", { textContent:
    `${clockFormat.format(board.checked_at * 1000)} 查询，共 ${board.rows.length} 趟，符合条件 ${rows.length} 趟` });
  if (!rows.length) {
    $("board").replaceChildren(el("p", { className: "empty", textContent: "这天没有符合条件的车次，可以放宽席别、车型或时间段。" }), footer);
    return;
  }
  const seats = board.seats.filter((seat) => rows.some((row) => row.seats[seat]));
  const place = (name, moment) => el("td", {}, el("span", { className: "moment", textContent: moment }), el("span", { className: "place", textContent: name }));
  $("board").replaceChildren(
    el("div", { className: "scroll" }, el("table", {},
      el("thead", {}, el("tr", {}, ...["车次", "出发", "到达", "历时", ...seats, ""].map((name) => el("th", { textContent: name })))),
      el("tbody", {}, ...rows.map((row) => el("tr", {},
        el("td", { className: "code", textContent: row.code }),
        place(row.from_name, row.depart),
        place(row.to_name, row.arrive),
        el("td", { className: "none", textContent: row.duration }),
        ...seats.map((seat) => el("td", {
          className: row.buyable.includes(seat) ? "some" : "none",
          textContent: row.seats[seat] || "–",
        })),
        el("td", {}, action(row, board)))))),
    ), footer);
}

function action(row, board) {
  if (row.buyable.length) return link(board.url, "去官网买");
  if (row.waitlist) return el("span", { className: "wait", textContent: "可候补" });
  return el("span", { className: "none", textContent: row.note === "预订" ? "" : row.note });
}

function paintLog() {
  $("log-empty").hidden = state.log.length > 0;
  $("log").replaceChildren(...state.log.map((entry) =>
    el("li", { className: entry.kind },
      el("time", { textContent: clockFormat.format(entry.at * 1000) }),
      el("strong", { textContent: entry.title }),
      entry.url ? link(entry.url, "打开") : el("span"),
      entry.body && el("p", { textContent: entry.body }))));
}

function paintPushNote() {
  const { bark, serverchan, robot } = state.settings;
  $("push-note").textContent = bark || serverchan || robot ? "已设置" : "没设置，离开电脑就收不到";
}

function paintOthers(others) {
  $("others").replaceChildren(...others.map((reminder) => {
    const remove = el("button", { type: "button", className: "quiet", textContent: "删除" });
    remove.addEventListener("click", () => attempt("other-error", () => post("/api/forget", { id: reminder.id })));
    return el("li", {}, timer(reminder.at),
      el("div", {}, el("strong", { textContent: reminder.title }),
        el("p", { className: "hint", textContent: `${stampFormat.format(reminder.at * 1000)} 开售` })), remove);
  }));
}

/* ---- 推送设置与其他开售 ---- */

const readSettings = () => ({
  bark: $("bark").value,
  serverchan: $("serverchan").value,
  robot: $("robot").value,
  auto_open: $("auto-open").checked,
});

$("push").addEventListener("change", () => post("/api/settings", readSettings())
  .catch((error) => { $("push-result").textContent = error.message; }));
$("push").addEventListener("click", async (event) => {
  const channel = event.target.dataset.test;
  if (!channel) return;
  event.target.disabled = true;
  $("push-result").textContent = "正在发送…";
  $("push-result").textContent = await post("/api/test-push", { channel, target: $(channel).value })
    .then(() => "已发出，看看手机有没有收到。", (error) => error.message);
  event.target.disabled = false;
});

$("other-form").addEventListener("submit", (event) => {
  event.preventDefault();
  allowNotifications();
  attempt("other-error", async () => {
    await post("/api/remind-other", { title: $("other-title").value, when: $("other-when").value, url: $("other-url").value });
    event.target.reset();
  });
});

/* ---- 通知与声音 ---- */

let audio = null;

/** 浏览器要求先有一次点击才准出声，所以第一次点页面时就准备好。 */
function unlockAudio() {
  audio ??= new AudioContext();
  audio.resume();
}
document.addEventListener("pointerdown", unlockAudio);
$("sound").addEventListener("click", () => chime(1));

function allowNotifications() {
  if ("Notification" in window && Notification.permission === "default") Notification.requestPermission();
}

/** delay 秒之后响一声。用音频时钟排程，页面在后台时也准。 */
function tone(delay, frequency, length) {
  if (audio?.state !== "running") return;
  const start = audio.currentTime + delay;
  const oscillator = new OscillatorNode(audio, { frequency });
  const gain = new GainNode(audio, { gain: 0 });
  gain.gain.setValueAtTime(0.3, start);
  gain.gain.exponentialRampToValueAtTime(0.001, start + length);
  oscillator.connect(gain).connect(audio.destination);
  oscillator.start(start);
  oscillator.stop(start + length);
}

function chime(times) {
  for (let i = 0; i < times; i++) {
    tone(i * 0.7, 880, 0.25);
    tone(i * 0.7 + 0.18, 1175, 0.45);
  }
}

const beeping = new Set();
/** 开售前最后 5 秒每秒一声短音，开售时一声长音，不用盯着屏幕数秒。 */
function scheduleBeeps(opensAt) {
  if (beeping.has(opensAt) || audio?.state !== "running") return;
  beeping.add(opensAt);
  for (let second = 5; second >= 0; second--) {
    const delay = opensAt - second - now();
    if (delay >= 0) tone(delay, second ? 740 : 1480, second ? 0.15 : 0.9);
  }
}

function announce(notice) {
  if (notice.kind !== "tip") { // 建议不急，记在“动态”里就行
    $("alert-title").textContent = notice.title;
    $("alert-body").textContent = notice.body;
    $("alert-link").hidden = !notice.url;
    $("alert-link").href = notice.url || "#";
    $("alert").hidden = false;
  }
  if (document.hidden) document.title = `【${notice.kind === "hit" ? "有票" : "提醒"}】${notice.title}`;

  if (notice.lead === 60) scheduleBeeps(notice.opens_at);
  chime({ hit: 3, reminder: 2, warning: 2, tip: 1 }[notice.kind]);
  if ("Notification" in window && Notification.permission === "granted") {
    const popup = new Notification(notice.title, { body: notice.body });
    popup.onclick = () => {
      window.focus();
      popup.close();
    };
  }
}

$("alert-close").addEventListener("click", () => { $("alert").hidden = true; });
document.addEventListener("visibilitychange", () => {
  if (!document.hidden) document.title = "购票助手";
});
