.pragma library

// The built-in looks: the Android app's quick themes Classic, Ortho, Fast and Vintage, and its Chalk keys.
// BoardArt.cpp draws the deck, the frets and the caps of each; here are the colours of the text on them, and
// of the pages around the board. `fret` is the height of the metal bars between the rows in design units,
// 0 where the look has none; `round` moves the small digits out of the corner of a very round cap.

var ALL = [
    {
        id: "classic", label: "Classic", dark: true, fret: 28, round: 0,
        legend: "#f2f2f2", mark: "#f2f2f2", space: "#cfcfd4", hint: "#9d9da8", strip: "#f2f2f2", stripLine: "#3a3a42", accent: "#a99bff",
        popup: "#2d2d34", popupInk: "#f2f2f2", chosen: "#7a68e8",
        page: "#0e0e12", ink: "#f2f2f2", dim: "#9292a0", line: "#26262e", off: "#3a3a44", danger: "#ff7a6b"
    },
    {
        id: "ortho", label: "Ortho", dark: true, fret: 0, round: 0,
        legend: "#dcd8f4", mark: "#dcd8f4", space: "#dcd8f4", hint: "#8a80c0", strip: "#e6e3f8", stripLine: "#2c2844", accent: "#a99bff",
        popup: "#1c1a2c", popupInk: "#f2f2f2", chosen: "#7a68e8",
        page: "#000000", ink: "#eceaf6", dim: "#8e89a8", line: "#1d1b2a", off: "#332f4a", danger: "#ff7a6b"
    },
    {
        id: "fast", label: "Fast", dark: true, fret: 28, round: 0,
        legend: "#fff4f1", mark: "#fff4f1", space: "#fff4f1", hint: "#ffb3a5", strip: "#ffe9e4", stripLine: "#5a2620", accent: "#ff8a72",
        popup: "#4a1610", popupInk: "#fff4f1", chosen: "#d13a24",
        page: "#140706", ink: "#ffeae5", dim: "#b08a83", line: "#2e1411", off: "#4c2822", danger: "#ff8a72"
    },
    {
        id: "vintage", label: "Vintage", dark: false, fret: 0, round: 0.05,
        legend: "#3a3a3c", mark: "#3a3a3c", space: "#3a3a3c", hint: "#77777a", strip: "#2e2e30", stripLine: "#bdbdbf", accent: "#4f63b8",
        popup: "#3f3f42", popupInk: "#ffffff", chosen: "#6f82d6",
        page: "#f1f1f1", ink: "#2b2b2d", dim: "#68686c", line: "#dcdcde", off: "#bfbfc3", danger: "#b3261e"
    },
    {
        id: "chalk", label: "Chalk", dark: false, fret: 0, round: 0,
        legend: "#393b38", mark: "#393b38", space: "#393b38", hint: "#b04330", strip: "#393b38", stripLine: "#cbc9c0", accent: "#b04330",
        popup: "#393b38", popupInk: "#fbf9f3", chosen: "#d9614d",
        page: "#f7f5ef", ink: "#393b38", dim: "#6b6c65", line: "#e3e0d6", off: "#c8c5ba", danger: "#b3261e"
    }
];

function of(id) {
    for (var i = 0; i < ALL.length; i++) if (ALL[i].id === id) return ALL[i];
    return ALL[0];
}
