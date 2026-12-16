// 兼容星图的可选圈标图层，与搜索共用同一份梅西耶编号和 J2000 坐标。
(function () {
  "use strict";
  var list = [];
  for (var n = 1; n <= 110; n++) {
    var id = "M" + n;
    var row = window.BeichenZH.messier(id);
    list.push({
      id: id,
      name: row.name,
      raHours: ((row.raDeg + 360) % 360) / 15,
      decDegrees: row.decDeg
    });
  }
  list.push({ id: "NGC7000", name: window.BeichenZH.translate("", "NGC7000"),
              raHours: 314.82 / 15, decDegrees: 44.33 });
  window.BeichenMessier = {
    list: list,
    byId: function (id) { return list.find(function (item) { return item.id === id; }); }
  };
})();
