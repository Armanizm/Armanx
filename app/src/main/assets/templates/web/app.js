// اسکریپت صفحه: شمارنده با ارقام فارسی و یادداشتی که در localStorage می‌ماند.
(function () {
  "use strict";
  const fa = new Intl.NumberFormat("fa-IR");
  const out = document.getElementById("count");
  const note = document.getElementById("note");
  let count = 0;

  document.getElementById("tap").addEventListener("click", function () {
    count += 1;
    out.textContent = fa.format(count);
  });

  try {
    note.value = localStorage.getItem("note") || "";
    note.addEventListener("input", function () { localStorage.setItem("note", note.value); });
  } catch (e) {
    // localStorage may be unavailable (private mode); the page still works.
  }
})();
