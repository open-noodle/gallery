import type { Season } from 'src/gallery/services/memory-rules/season.util.js';

/**
What `describe.ts` knows of a language besides the names of its months and of countries, which come from Intl. Accents and
case do not matter. English is always understood too.
*/
export type DescribeWords = {
  /** "this year", "last summer": before or after the period, as the language has it. */
  now: string[];
  last: string[];
  year: string[];
  month: string[];
  week: string[];
  /** Where a year has a word of its own for it. */
  lastYear?: string[];
  thisYear?: string[];
  today: string[];
  yesterday: string[];
  seasons: Record<Season, string[]>;
  favorites: string[];
  relative: DescribeRelative;
  /** Says nothing about what is on a photo: small words, and what one asks for ("make a collage of my best photos"). */
  noise: string[];
};

/** Times counted from today. Each is one or more words. */
export type DescribeRelative = {
  /** "one", "two" and so on, up to where people write numbers as words. */
  counts: string[][];
  years: string[];
  months: string[];
  weeks: string[];
  days: string[];
  /** "ago": in front of "two years", or behind it. */
  agoBefore?: string[];
  agoAfter?: string[];
  /** "the last five years". */
  lastFew: string[];
  /** "the summer before last". */
  beforeLast?: string[];
  yearBeforeLast?: string[];
  /** "since 2015", "2015 till now". */
  since: string[];
  tillNow: string[];
  /** "around 2019". */
  about: string[];
  /** "2019 or 2020". */
  or: string[];
};

const list = (words: string) => words.split(' ');
const phrases = (words: string) => words.split('|');
/** "one an a, two, three": the first is 1. */
const counts = (words: string) => words.split(', ').map((number) => phrases(number));

export const describeWords: Record<string, DescribeWords> = {
  en: {
    now: list('this current'),
    last: list('last past previous'),
    year: ['year'],
    month: ['month'],
    week: ['week'],
    today: ['today'],
    yesterday: ['yesterday'],
    seasons: { spring: ['spring'], summer: ['summer'], autumn: ['autumn', 'fall'], winter: ['winter'] },
    favorites: list('favorite favorites favourite favourites'),
    relative: {
      counts: counts(
        'one|a|an, two|a couple of|couple of, three, four, five, six, seven, eight, nine, ten, eleven, twelve',
      ),
      years: phrases('years|year'),
      months: phrases('months|month'),
      weeks: phrases('weeks|week'),
      days: phrases('days|day'),
      agoAfter: ['ago'],
      lastFew: phrases('last|past|previous'),
      beforeLast: ['before last'],
      since: ['since'],
      tillNow: phrases('till now|until now|to now|till today|until today|to today|up to now'),
      about: phrases('around|about|circa|roughly'),
      or: ['or'],
    },
    noise: list(
      'a an the s of in on at to from for with and or by my our your his her their its me us we i is are was were be will would can may that which when where this last make create show give build put turn into some all any few photo photos picture pictures pic pics image images shot shots collage collages film movie video videos clip slideshow memory memories best nice please together during while about out',
    ),
  },
  de: {
    now: list('dieser diese dieses diesem diesen'),
    last: list('letzter letzte letztes letztem letzten voriges vorigen vergangenes vergangenen'),
    year: list('jahr jahres jahre'),
    month: list('monat monats'),
    week: ['woche'],
    today: ['heute'],
    yesterday: ['gestern'],
    seasons: { spring: list('fruhling fruhjahr'), summer: ['sommer'], autumn: ['herbst'], winter: ['winter'] },
    favorites: list('favorit favoriten lieblingsfoto lieblingsfotos lieblingsbild lieblingsbilder'),
    relative: {
      counts: counts('ein|eine|einem|einer|einen, zwei, drei, vier, funf, sechs, sieben, acht, neun, zehn, elf, zwolf'),
      years: phrases('jahr|jahre|jahren'),
      months: phrases('monat|monate|monaten'),
      weeks: phrases('woche|wochen'),
      days: phrases('tag|tage|tagen'),
      agoBefore: ['vor'],
      lastFew: phrases('letzten|vergangenen|letzte'),
      beforeLast: phrases('vorletzter|vorletzte|vorletztes|vorletztem|vorletzten'),
      since: phrases('seit|ab'),
      tillNow: phrases('bis heute|bis jetzt'),
      about: phrases('um|etwa|ca|circa|ungefahr'),
      or: ['oder'],
    },
    noise: list(
      'ein eine einen einem einer der die das den dem des von vom im in am an auf aus zu zum zur fur mit und oder bei mein meine meinen meiner meinem unser unsere unseren uns mich mir ich wir ist sind war waren mach mache mir erstelle zeige bitte alle einige foto fotos bild bilder collage collagen film video videos erinnerung erinnerungen beste besten schone schonsten als wo',
    ),
  },
  fr: {
    now: list('ce cet cette'),
    last: list('dernier derniere derniers dernieres passe passee'),
    year: list('annee an'),
    month: ['mois'],
    week: ['semaine'],
    today: ['aujourd hui'],
    yesterday: ['hier'],
    seasons: { spring: ['printemps'], summer: ['ete'], autumn: ['automne'], winter: ['hiver'] },
    favorites: list('favori favoris favorite favorites preferee preferees prefere preferes'),
    relative: {
      counts: counts('un|une, deux, trois, quatre, cinq, six, sept, huit, neuf, dix, onze, douze'),
      years: phrases('an|ans|annee|annees'),
      months: ['mois'],
      weeks: phrases('semaine|semaines'),
      days: phrases('jour|jours'),
      agoBefore: ['il y a'],
      lastFew: phrases('derniers|dernieres'),
      beforeLast: phrases('avant dernier|avant derniere'),
      since: ['depuis'],
      tillNow: phrases('jusqu a aujourd hui|a aujourd hui|jusqu a maintenant|a maintenant'),
      about: phrases('vers|environ|autour de'),
      or: ['ou'],
    },
    noise: list(
      'un une des le la les l d de du en dans au aux a pour avec et ou par sur mon ma mes notre nos moi nous je est sont etait fais faire cree creer montre quelques tous toutes photo photos image images collage collages film video videos souvenir souvenirs meilleur meilleure meilleurs meilleures belles beaux plus s il te plait',
    ),
  },
  it: {
    now: list('questo questa quest'),
    last: list('scorso scorsa ultimo ultima passato passata'),
    year: ['anno'],
    month: ['mese'],
    week: ['settimana'],
    today: ['oggi'],
    yesterday: ['ieri'],
    seasons: { spring: ['primavera'], summer: ['estate'], autumn: ['autunno'], winter: ['inverno'] },
    favorites: list('preferita preferite preferito preferiti'),
    relative: {
      counts: counts('un|uno|una, due, tre, quattro, cinque, sei, sette, otto, nove, dieci, undici, dodici'),
      years: phrases('anno|anni'),
      months: phrases('mese|mesi'),
      weeks: phrases('settimana|settimane'),
      days: phrases('giorno|giorni'),
      agoAfter: ['fa'],
      lastFew: phrases('ultimi|ultime'),
      beforeLast: phrases('penultimo|penultima'),
      since: phrases('dal|dall|da'),
      tillNow: phrases('fino a oggi|fino ad oggi|a oggi|ad oggi|fino a ora|fino ad ora'),
      about: phrases('circa|verso|verso il|intorno al'),
      or: ['o'],
    },
    noise: list(
      'un uno una il lo la i gli le l d di del della dei delle dello in nel nella nell negli nelle nei a al alla agli per con e o da dal dalla su mio mia miei mie nostro nostra nostri nostre me noi fai fare crea mostra alcune tutte tutti foto immagine immagini collage film video ricordo ricordi migliore migliori belle piu',
    ),
  },
  nl: {
    now: list('dit deze'),
    last: list('vorig vorige afgelopen laatste'),
    year: ['jaar'],
    month: ['maand'],
    week: ['week'],
    today: ['vandaag'],
    yesterday: ['gisteren'],
    seasons: { spring: list('lente voorjaar'), summer: ['zomer'], autumn: ['herfst'], winter: ['winter'] },
    favorites: list('favoriet favoriete favorieten'),
    relative: {
      counts: counts('een, twee, drie, vier, vijf, zes, zeven, acht, negen, tien, elf, twaalf'),
      years: phrases('jaar|jaren'),
      months: phrases('maand|maanden'),
      weeks: phrases('week|weken'),
      days: phrases('dag|dagen'),
      agoAfter: ['geleden'],
      lastFew: phrases('afgelopen|laatste'),
      beforeLast: phrases('voorvorig|voorvorige'),
      since: phrases('sinds|vanaf'),
      tillNow: phrases('tot nu|tot nu toe|tot vandaag|tot heden'),
      about: phrases('rond|ongeveer|omstreeks|circa'),
      or: ['of'],
    },
    noise: list(
      'een de het van in op aan bij te naar uit voor met en of mijn onze ons mij ik wij is zijn was waren maak toon alle enkele foto fotos s afbeelding afbeeldingen collage collages film video videos herinnering herinneringen beste mooiste mooie',
    ),
  },
  pl: {
    now: list('ten ta to tego tym tej biezacy'),
    last: list(
      'zeszly zeszla zeszle zeszlego zeszlym zeszlej ostatni ostatnia ostatnie ostatniego ostatnim ostatniej ubiegly ubieglego',
    ),
    year: list('rok roku'),
    month: list('miesiac miesiaca miesiacu'),
    week: list('tydzien tygodnia tygodniu'),
    today: ['dzisiaj', 'dzis'],
    yesterday: ['wczoraj'],
    seasons: {
      spring: list('wiosna wiosny wiosne'),
      summer: list('lato lata latem'),
      autumn: list('jesien jesieni jesienia'),
      winter: list('zima zimy zime'),
    },
    favorites: list('ulubiony ulubiona ulubione ulubionych'),
    relative: {
      counts: counts(
        'jeden|jedna|jedno, dwa|dwie|dwoch, trzy|trzech, cztery|czterech, piec|pieciu, szesc|szesciu, siedem|siedmiu, osiem|osmiu, dziewiec|dziewieciu, dziesiec|dziesieciu, jedenascie|jedenastu, dwanascie|dwunastu',
      ),
      years: phrases('rok|roku|lata|lat'),
      months: phrases('miesiac|miesiace|miesiecy'),
      weeks: phrases('tydzien|tygodnie|tygodni'),
      days: phrases('dzien|dni'),
      agoAfter: ['temu'],
      lastFew: phrases('ostatnie|ostatnich'),
      beforeLast: phrases('przedostatni|przedostatnia|przedostatnie|przedostatniego|przedostatnim|przedostatniej'),
      since: ['od'],
      tillNow: phrases('do dzis|do dzisiaj|do teraz'),
      about: phrases('okolo|ok'),
      or: phrases('lub|albo'),
    },
    noise: list(
      'w we z ze na do od o i oraz lub dla przy po moj moja moje moich nasz nasza nasze naszych mnie nam ja my jest sa byl zrob stworz utworz pokaz wszystkie kilka zdjecie zdjecia zdjec fotografie obraz obrazy kolaz kolaze film wideo wspomnienie wspomnienia najlepsze ladne',
    ),
  },
  es: {
    now: list('este esta'),
    last: list('pasado pasada ultimo ultima'),
    year: ['ano'],
    month: ['mes'],
    week: ['semana'],
    today: ['hoy'],
    yesterday: ['ayer'],
    seasons: { spring: ['primavera'], summer: ['verano'], autumn: ['otono'], winter: ['invierno'] },
    favorites: list('favorita favoritas favorito favoritos preferidas preferidos'),
    relative: {
      counts: counts('un|una|uno, dos, tres, cuatro, cinco, seis, siete, ocho, nueve, diez, once, doce'),
      years: phrases('ano|anos'),
      months: phrases('mes|meses'),
      weeks: phrases('semana|semanas'),
      days: phrases('dia|dias'),
      agoBefore: ['hace'],
      lastFew: phrases('ultimos|ultimas'),
      beforeLast: phrases('antepasado|antepasada'),
      since: ['desde'],
      tillNow: phrases('hasta hoy|hasta ahora|a hoy'),
      about: phrases('hacia|alrededor de|sobre'),
      or: ['o'],
    },
    noise: list(
      'un una unos unas el la los las lo de del en a al para con y e o u por sobre mi mis nuestro nuestra nuestros nuestras me nos yo es son era haz hacer crea crear muestra algunas todas todos foto fotos imagen imagenes collage collages pelicula video videos recuerdo recuerdos mejor mejores bonitas mas',
    ),
  },
  ru: {
    now: list('этот эта это этого этом этой этим'),
    last: list('прошлый прошлая прошлое прошлого прошлом прошлой прошлым последний последнего последней последнем'),
    year: list('год года году'),
    month: list('месяц месяца месяце'),
    week: list('неделя недели неделе неделю'),
    today: ['сегодня'],
    yesterday: ['вчера'],
    seasons: {
      spring: list('весна весны весну веснои'),
      summer: list('лето лета летом'),
      autumn: list('осень осени осенью'),
      winter: list('зима зимы зиму зимои'),
    },
    favorites: list('избранное избранные избранных любимые любимых'),
    relative: {
      counts: counts(
        'один|одна|одну, два|две|двух, три|трех, четыре|четырех, пять|пяти, шесть|шести, семь|семи, восемь|восьми, девять|девяти, десять|десяти, одиннадцать|одиннадцати, двенадцать|двенадцати',
      ),
      years: phrases('год|года|лет'),
      months: phrases('месяц|месяца|месяцев'),
      weeks: phrases('неделю|недели|недель'),
      days: phrases('день|дня|днеи'),
      agoAfter: phrases('назад|тому назад'),
      lastFew: phrases('последние|последних'),
      beforeLast: phrases('позапрошлыи|позапрошлая|позапрошлое|позапрошлого|позапрошлом|позапрошлои|позапрошлым'),
      since: phrases('с|со'),
      tillNow: phrases('до сих пор|до сегодня|до сеичас|по сеи день'),
      about: phrases('около|примерно'),
      or: ['или'],
    },
    noise: list(
      'в во с со на из от до о об и или для у по мои моя мое моих наш наша наши наших меня мне нас я мы сделаи создаи покажи все несколько фото фотография фотографии фотографии картинки снимки коллаж коллажи фильм видео воспоминание воспоминания лучшие красивые',
    ),
  },
  zh: {
    now: list('这 這 本'),
    last: list('上 上个 上個'),
    year: ['年'],
    month: ['月'],
    week: list('周 週 星期'),
    lastYear: ['去年'],
    thisYear: ['今年'],
    today: ['今天'],
    yesterday: ['昨天'],
    seasons: {
      spring: list('春天 春季'),
      summer: list('夏天 夏季'),
      autumn: list('秋天 秋季'),
      winter: list('冬天 冬季'),
    },
    favorites: list('收藏 最爱 最愛 喜欢 喜歡'),
    relative: {
      counts: counts('一, 二|两|兩, 三, 四, 五, 六, 七, 八, 九, 十, 十一, 十二'),
      years: ['年'],
      months: phrases('个月|個月'),
      weeks: phrases('周|週|星期|个星期|個星期'),
      days: phrases('天|日'),
      agoAfter: phrases('前|以前|之前'),
      lastFew: phrases('最近|过去|過去|近'),
      yearBeforeLast: ['前年'],
      since: phrases('自|从|從'),
      tillNow: phrases('至今|到现在|到現在|以来|以來'),
      about: phrases('大约|大約'),
      or: phrases('或|或者'),
    },
    noise: list(
      '照片 相片 图片 圖片 拼贴 拼貼 拼图 拼圖 电影 電影 影片 视频 視頻 回忆 回憶 制作 製作 创建 創建 我们 我們 一些 一个 一個 一张 一張 做 用 和 与 與 的 在 我 从 從 把 请 請 里 裡 时 時',
    ),
  },
};
