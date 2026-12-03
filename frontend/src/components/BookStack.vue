<template>
  <div class="book-stack" aria-hidden="true">
    <div class="folio folio-back"></div>
    <div class="folio folio-front">
      <i class="index-tab tab-top"></i><i class="index-tab tab-bottom"></i>
      <div class="cover"><span class="cover-label"><b></b><i></i></span></div>
      <span class="ribbon"></span>
    </div>
  </div>
</template>

<style scoped>
.book-stack { position: relative; width: 232px; height: 154px; flex: none; pointer-events: none; }
.folio { position: absolute; inset: 17px 28px 12px 30px; border-radius: 4px 10px 9px 4px; }
.folio-back { transform: rotate(9deg) translate(15px, 2px); background: #97afa9; border: 1px solid #637f83; box-shadow: 0 8px 0 #c7d5c8, 0 10px 0 #66828b; }
.folio-front { transform: rotate(-9deg); background: repeating-linear-gradient(0deg,#d6d6c8 0 1px,#f4efdc 1px 3px); box-shadow: 0 2px 0 #566389, 2px 14px 24px #101b4545; }
.cover { position: absolute; inset: -6px 0 8px -2px; border-radius: inherit; background: linear-gradient(90deg,#6878aa 0 8px,#394977 9px 11px,#6678ac 12px,#8294c1 14px,#7183b3 100%); border: 1px solid #9aa7cb; }
.cover-label { position: absolute; left: 30px; top: 26px; width: 76px; height: 49px; padding: 14px 10px; background: #f2ecd4; box-shadow: inset 0 0 0 4px #f2ecd4, inset 0 0 0 5px #bdbaa5; }
.cover-label b, .cover-label i { display: block; height: 3px; width: 72%; background: #606d82; margin: 1px 0 6px; }
.cover-label i { width: 47%; height: 2px; background: #a6a692; }
.index-tab { position: absolute; right: -8px; width: 14px; height: 21px; border-radius: 0 4px 4px 0; }
.tab-top { top: 17px; background: #d2bb96; }
.tab-bottom { top: 51px; background: #9ec8c3; }
.ribbon { position: absolute; right: 22px; top: -6px; bottom: -9px; width: 15px; background: #ebdb8a; clip-path: polygon(0 0,100% 0,100% 100%,50% 93%,0 100%); }
</style>
