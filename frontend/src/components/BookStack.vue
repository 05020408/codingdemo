<template>
  <div class="book-stack" aria-hidden="true">
    <div class="volume volume-base"><i></i><b></b></div>
    <div class="volume volume-middle"><i></i><b></b></div>
    <div class="volume volume-top"><i></i><b></b><span></span></div>
  </div>
</template>

<style scoped>
.book-stack {
  position: relative;
  width: 242px;
  height: 155px;
  flex: none;
  pointer-events: none;
  filter: drop-shadow(4px 12px 7px #071e2655);
}
.volume {
  position: absolute;
  width: 202px;
  height: 92px;
  background: var(--binding);
  clip-path: polygon(0 33%, 62% 0, 100% 45%, 100% 64%, 37% 100%, 0 54%);
}
.volume::before, .volume::after, .volume i, .volume b, .volume span {
  content: ""; display: block; position: absolute; inset: 0;
}
.volume::before { background: var(--cover); clip-path: polygon(0 33%, 62% 0, 100% 45%, 37% 81%); }
.volume::after {
  background: repeating-linear-gradient(165deg, #e8e2cd 0 2px, #c8c6b6 2px 3px);
  clip-path: polygon(38% 84%, 99% 49%, 99% 60%, 38% 95%);
}
.volume i { background: #ffffff55; clip-path: polygon(4% 38%, 66% 5%, 67% 6%, 5% 40%); }
.volume b { background: #ffffff40; clip-path: polygon(3% 42%, 5% 44%, 5% 56%, 3% 54%); }
.volume-base { --cover: #df9e69; --binding: #aa6847; bottom: 0; left: 6px; transform: rotate(-3deg); }
.volume-middle { --cover: #e7e3bd; --binding: #a6a57e; bottom: 25px; left: 0; transform: rotate(4deg); }
.volume-top { --cover: #86bcb0; --binding: #427e77; bottom: 49px; left: 12px; transform: rotate(-7deg); }
.volume-top span { background: #e0f0d3; clip-path: polygon(30% 36%, 56% 22%, 58% 24%, 32% 38%, 34% 41%, 50% 33%, 52% 35%, 34% 45%, 27% 37%); }
</style>
