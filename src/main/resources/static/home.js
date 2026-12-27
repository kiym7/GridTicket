(() => {
  "use strict";
  // Editorial film notes. The catalogue, posters, session times and prices come from the API.
  const notes = new Map([
    [
      "星际穿越",
      [
        "Interstellar",
        2014,
        "科幻",
        "克里斯托弗·诺兰执导。为寻找人类的新家园，库珀告别女儿，向虫洞另一端的未知星系启航。",
      ],
    ],
    [
      "长安三万里",
      [
        "Chang An",
        2023,
        "动画",
        "高适在军营中回望与李白的半生交游，盛唐的长安与诗人们的命运在回忆中展开。",
      ],
    ],
    [
      "马达加斯加的企鹅",
      [
        "Penguins of Madagascar",
        2014,
        "动画",
        "企鹅四人组与北风特工队联手，阻止章鱼戴夫向企鹅们复仇。",
      ],
    ],
    [
      "蜡笔小新：我们的恐龙日记",
      [
        "Crayon Shin-chan: Our Dinosaur Diary",
        2024,
        "动画",
        "小新和春日部防卫队在暑假里结识了小恐龙纳纳。恐龙主题乐园发生意外后，他们一起踏上了守护新朋友的冒险。",
      ],
    ],
    [
      "千与千寻",
      [
        "Spirited Away",
        2001,
        "动画",
        "千寻误入神灵的汤屋，为救回父母开始工作，努力守住自己的名字。",
      ],
    ],
    [
      "盗梦空间",
      [
        "Inception",
        2010,
        "科幻",
        "柯布带领团队潜入层层嵌套的梦境，试图在一个人的潜意识中种下念头。",
      ],
    ],
    [
      "复仇者联盟4：终局之战",
      [
        "Avengers: Endgame",
        2019,
        "科幻",
        "灭霸打响响指五年后，幸存的复仇者再次集结，穿越时间寻找无限宝石，试图带回消失的伙伴。",
      ],
    ],
    [
      "飞驰人生2",
      [
        "Pegasus 2",
        2024,
        "喜剧",
        "昔日车手张驰与老搭档重组车队，再次驶向巴音布鲁克拉力赛。",
      ],
    ],
    [
      "寻梦环游记",
      [
        "Coco",
        2017,
        "动画",
        "热爱音乐的米格误入亡灵世界，在回家的途中揭开家族往事。",
      ],
    ],
    [
      "龙猫",
      [
        "My Neighbor Totoro",
        1988,
        "动画",
        "两姐妹随父亲搬到乡下，在老屋旁的树林里遇见了龙猫。",
      ],
    ],
    [
      "机器人总动员",
      [
        "WALL·E",
        2008,
        "动画",
        "独自在地球上清理垃圾的瓦力遇见探测机器人伊娃，跟随她踏上了一段太空之旅。",
      ],
    ],
    [
      "疯狂动物城",
      [
        "Zootopia",
        2016,
        "动画",
        "兔子警官朱迪与狐狸尼克联手，在动物城追查一起失踪案。",
      ],
    ],
    [
      "头脑特工队",
      [
        "Inside Out",
        2015,
        "动画",
        "莱莉搬到旧金山后，乐乐和忧忧意外离开大脑总部，穿过她的记忆寻找归路。",
      ],
    ],
    [
      "坏蛋联盟",
      [
        "The Bad Guys",
        2022,
        "动画",
        "一场盗窃失手后，大坏狼带着伙伴们假装改邪归正，却在第一次被当成好人时动了真心。",
      ],
    ],
    [
      "哪吒之魔童降世",
      [
        "Ne Zha",
        2019,
        "动画",
        "魔丸转世的哪吒在陈塘关长大，与龙族少年敖丙相遇，共同面对各自的宿命。",
      ],
    ],
  ]);
  const displayOrder = new Map(
    Array.from(notes.keys(), (title, index) => [title, index]),
  );
  const retiredTitles = new Set([
    "海绵宝宝",
    "流浪地球2",
    "沙丘2",
    "教父",
    "复仇者联盟",
  ]);
  const backdrops = new Map([
    ["星际穿越", "interstellar"],
    ["长安三万里", "chang-an"],
    ["马达加斯加的企鹅", "penguins-of-madagascar"],
    ["哪吒之魔童降世", "ne-zha"],
    ["千与千寻", "spirited-away"],
    ["盗梦空间", "inception"],
    ["复仇者联盟4：终局之战", "avengers-endgame"],
    ["飞驰人生2", "pegasus-2"],
    ["寻梦环游记", "coco"],
    ["龙猫", "my-neighbor-totoro"],
    ["机器人总动员", "wall-e"],
    ["疯狂动物城", "zootopia"],
    ["头脑特工队", "inside-out"],
    ["坏蛋联盟", "the-bad-guys"],
    ["蜡笔小新：我们的恐龙日记", "crayon-shin-chan"],
  ]);
  const $ = (id) => document.getElementById(id);
  function node(tag, text, className) {
    const element = document.createElement(tag);
    if (text != null) element.textContent = text;
    if (className) element.className = className;
    return element;
  }
  function message(box, text, retry) {
    const note = node("p", text, "empty-note");
    if (retry) {
      const button = node("button", "重试", "btn btn-outline");
      button.onclick = retry;
      note.append(button);
    }
    box.replaceChildren(note);
  }
  const films = { all: [], selected: null, genre: "全部" };
  let filmRequest = 0,
    scheduleRequest = 0,
    geoRequest = 0;
  let nearby = new Map();
  const areaLocations = {
    center: { x: 116.32, y: 39.98, label: "北京市中心" },
    zgc: { x: 116.316833, y: 39.984253, label: "中关村" },
    guomao: { x: 116.458375, y: 39.908722, label: "国贸" },
    wangjing: { x: 116.470183, y: 39.996174, label: "望京" },
  };
  let userLocation = areaLocations.center;
  const money = (value) => "¥" + Number(value).toFixed(2);
  const booking = (show) =>
    "/seats.html?screeningId=" + encodeURIComponent(show.screeningId);
  function screenings(list) {
    // LocalDateTime in this API represents a Beijing cinema wall clock.
    return list
      .filter(
        (s) =>
          !retiredTitles.has(s.movieTitle) &&
          s.status === 1 &&
          s.startTime.slice(11, 16) >= "10:00" &&
          s.startTime.slice(0, 10) === s.endTime?.slice(0, 10) &&
          s.endTime.slice(11, 19) <= "23:00:00" &&
          Date.parse(s.startTime + "+08:00") > Date.now(),
      )
      .sort((a, b) => a.startTime.localeCompare(b.startTime));
  }
  function poster(movie, lazy = false) {
    const img = node("img");
    img.alt = `《${movie.title}》发行海报`;
    img.loading = lazy ? "lazy" : "eager";
    if (movie.posterUrl) img.src = movie.posterUrl;
    return img;
  }
  function renderWall() {
    const visible = films.all.filter(
      (m) => films.genre === "全部" || notes.get(m.title)?.[2] === films.genre,
    );
    $("movieCount").textContent = visible.length + " 部";
    $("movieWall").replaceChildren(
      ...visible.map((m) => {
        const card = node("button", null, "movie-card");
        card.type = "button";
        card.dataset.movieId = String(m.id);
        card.setAttribute("aria-label", `${m.title}，查看场次`);
        const image = node("span", null, "card-image");
        image.append(poster(m, true), node("span", "", "card-action"));
        const sub = [notes.get(m.title)?.[2], `${m.durationMin} 分钟`]
          .filter(Boolean)
          .join(" · ");
        card.append(
          image,
          node("span", m.title, "card-title"),
          node("span", sub, "card-detail"),
        );
        card.onclick = () => {
          selectFilm(m);
          $("screenings").scrollIntoView();
        };
        return card;
      }),
    );
    reflectSelection();
  }
  function reflectSelection() {
    document.querySelectorAll(".movie-card").forEach((card) => {
      const active = card.dataset.movieId === String(films.selected?.id);
      card.setAttribute("aria-pressed", String(active));
      const action = card.querySelector(".card-action");
      action.textContent = active ? "已选影片" : "";
      action.hidden = !active;
    });
  }
  function renderGenres() {
    const genres = [
      "全部",
      ...new Set(films.all.map((m) => notes.get(m.title)?.[2]).filter(Boolean)),
    ];
    $("genreFilters").replaceChildren(
      ...genres.map((genre) => {
        const button = node("button", genre);
        button.type = "button";
        button.setAttribute("aria-pressed", String(genre === films.genre));
        button.onclick = () => {
          films.genre = genre;
          Array.from($("genreFilters").children).forEach((b) =>
            b.setAttribute("aria-pressed", String(b === button)),
          );
          renderWall();
        };
        return button;
      }),
    );
  }
  function featureFilm(movie) {
    const [original, year, genre, synopsis] = notes.get(movie.title) || [];
    $("featureTitle").textContent = movie.title;
    $("originalTitle").textContent = original || "";
    $("featureMeta").replaceChildren(
      ...[year, genre, `${movie.durationMin} 分钟`]
        .filter(Boolean)
        .map((text) => node("span", text)),
    );
    $("synopsis").textContent = synopsis || "";
    $("heroPoster").replaceChildren(poster(movie));
    $("heroPoster").hidden = !movie.posterUrl;
    const art = $("featureArt");
    const backdrop = backdrops.get(movie.title);
    art.style.backgroundImage = backdrop
      ? `url('/img/posters/${backdrop}-backdrop.jpg')`
      : "";
    $("featurePager").hidden = films.all.length < 2;
    const number = (value) => String(value).padStart(2, "0");
    $("filmIndex").replaceChildren(
      node("b", number(films.all.indexOf(movie) + 1)),
      ` / ${number(films.all.length)}`,
    );
    $("featureBuy").hidden = true;
    $("featureBuy").removeAttribute("href");
    $("nextShow").textContent = "正在查询场次…";
  }
  function showNearest(show) {
    if (!show) {
      $("nextShow").textContent = "暂无场次";
      return;
    }
    const time = show.startTime;
    $("nextShow").replaceChildren(
      `最近一场　${time.slice(5, 10).replace("-", "/")} ${time.slice(11, 16)} · ${show.hallName}`,
      node("strong", money(show.price)),
    );
    $("featureBuy").href = booking(show);
    $("featureBuy").hidden = false;
  }
  function renderShows(list) {
    if (!list.length) {
      message($("showList"), "暂无场次");
      return;
    }
    $("showList").replaceChildren(
      ...list.map((s) => {
        const row = node("div", null, "show-row");
        const time = node("div", s.startTime.slice(11, 16), "show-time");
        time.append(node("small", s.startTime.slice(0, 10)));
        const detail = node("div", s.movieTitle, "show-detail");
        detail.append(
          node(
            "small",
            [
              nearby.get(s.cinemaId)?.name,
              s.hallName,
              `${s.rows} 排 × ${s.cols} 座`,
            ]
              .filter(Boolean)
              .join(" · "),
          ),
        );
        const link = node("a", "选座购票", "btn btn-gold");
        link.href = booking(s);
        row.append(
          time,
          detail,
          node("strong", money(s.price), "show-price"),
          link,
        );
        return row;
      }),
    );
  }
  async function selectFilm(movie) {
    const featureId = ++filmRequest,
      scheduleId = ++scheduleRequest;
    films.selected = movie;
    reflectSelection();
    featureFilm(movie);
    $("screenScope").textContent = movie.title;
    document
      .querySelectorAll(".cinema-card")
      .forEach((b) => b.setAttribute("aria-pressed", "false"));
    message($("showList"), "正在查询场次…");
    try {
      const list = screenings(
        await GT.api(`/api/movies/${movie.id}/screenings`),
      );
      if (featureId === filmRequest) showNearest(list[0]);
      if (scheduleId === scheduleRequest) renderShows(list);
    } catch (e) {
      if (featureId === filmRequest) $("nextShow").textContent = "场次读取失败";
      if (scheduleId === scheduleRequest)
        message($("showList"), e.message, () => selectFilm(movie));
    }
  }
  function stepFilm(step) {
    const all = films.all;
    if (all.length)
      selectFilm(
        all[(all.indexOf(films.selected) + step + all.length) % all.length],
      );
  }
  $("prevFilm").onclick = () => stepFilm(-1);
  $("nextFilm").onclick = () => stepFilm(1);
  async function loadMovies() {
    try {
      films.all = (await GT.api("/api/movies"))
        .filter((movie) => !retiredTitles.has(movie.title))
        .sort(
          (a, b) =>
            (displayOrder.get(a.title) ?? notes.size) -
            (displayOrder.get(b.title) ?? notes.size),
        );
      if (!films.all.length) {
        $("featureTitle").textContent = "暂无影片";
        $("nextShow").textContent = "暂无场次";
        message($("movieWall"), "暂无影片");
        return;
      }
      renderGenres();
      renderWall();
      await selectFilm(
        films.all.find((m) => m.title === "星际穿越") || films.all[0],
      );
    } catch (e) {
      $("featureTitle").textContent = "片单读取失败";
      $("nextShow").textContent = "请重试加载片单";
      message($("movieWall"), e.message, loadMovies);
    }
  }
  async function cinemaShows(cinema, card) {
    const version = ++scheduleRequest;
    document
      .querySelectorAll(".cinema-card")
      .forEach((b) => b.setAttribute("aria-pressed", String(card === b)));
    $("screenScope").textContent = cinema.name;
    message($("showList"), "正在查询场次…");
    $("screenings").scrollIntoView();
    try {
      const list = screenings(
        await GT.api(`/api/cinema/${cinema.id}/screenings`),
      );
      if (version === scheduleRequest) renderShows(list);
    } catch (e) {
      if (version === scheduleRequest)
        message($("showList"), e.message, () => cinemaShows(cinema, card));
    }
  }
  function applyAreaSelection() {
    const area = areaLocations[$("area").value] || areaLocations.center;
    userLocation = { x: area.x, y: area.y };
    $("cinemaLocation").textContent =
      "当前位置：" + area.label + "，按距离显示附近影院";
  }

  async function loadCinemas() {
    const version = ++geoRequest;
    const query = new URLSearchParams({
      x: userLocation.x,
      y: userLocation.y,
      radius: $("radius").value,
    });
    message($("cinemaCards"), "正在查找附近影院…");
    try {
      const cinemas = await GT.api("/api/cinema/nearby?" + query);
      if (version !== geoRequest) return;
      nearby = new Map(cinemas.map((c) => [c.id, c]));
      if (!cinemas.length) {
        message(
          $("cinemaCards"),
          "范围内没有影院，可以扩大搜索半径后再查找。",
        );
        return;
      }
      $("cinemaCards").replaceChildren(
        ...cinemas.map((c) => {
          const card = node("button", null, "cinema-card");
          card.type = "button";
          card.setAttribute("aria-label", c.name + "，查看场次");
          card.setAttribute("aria-pressed", "false");
          const distance = node("span", null, "cinema-distance");
          distance.innerHTML = GT.icon("pin");
          distance.append(c.distanceKm + " km");
          card.append(
            node("strong", c.name),
            distance,
            node("small", c.address),
          );
          card.onclick = () => cinemaShows(c, card);
          return card;
        }),
      );
    } catch (e) {
      if (version === geoRequest)
        message($("cinemaCards"), e.message, loadCinemas);
    }
  }
  $("geoToggle").onclick = () => {
    const form = $("geoForm");
    form.hidden = !form.hidden;
    $("geoToggle").setAttribute("aria-expanded", String(!form.hidden));
  };
  $("geoForm").onsubmit = (e) => {
    e.preventDefault();
    applyAreaSelection();
    loadCinemas();
  };
  $("area").addEventListener("change", () => {
    applyAreaSelection();
    loadCinemas();
  });
  loadMovies();
  loadCinemas();
})();
