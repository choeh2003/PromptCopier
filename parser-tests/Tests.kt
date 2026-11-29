import com.choeh.promptcopier.*

var fails = 0
fun check(name: String, ok: Boolean, info: String) { println((if (ok) "PASS " else "FAIL ") + name + " — " + info); if (!ok) fails++ }
fun sp(vararg l: String) = l.joinToString("\n\n")   // boards put a blank line between lines

fun main() {
    // 1. 나유타: bare names in the path, "A=… B=…" and "1-… 2-…" lists above the link
    val t1 = sp("이름: 나유타", "## 코드 선택", "###의상코드", "A=평상복 B=바니걸복 C=메이드복 D=경찰복 E=단발",
        "###상황코드", "1-무표정 2-기쁨 3-화남 4-슬픔 13-뽀뽀/키스 17-머리쓰담 등등",
        "출력양식: ![](https://pub-25b2.r2.dev/의상코드/상황코드.webp)")
    ImageCodes.parse(t1).let { r -> check("나유타", r.items.size == 5 * 6 && r.items[0].src.endsWith("/A/1.webp") && r.items.any { it.src.endsWith("/E/17.webp") }, "${r.items.size} ${r.items.firstOrNull()?.src} ${r.items.firstOrNull()?.label}") }

    // 2. 레제: [slot] brackets, "레제:REZE", heading "이미지" + "01 기본" lines below the link
    val t2 = sp("## 이미지 출력규칙", "- 같은 상황코드 연속 출력 금지", "- 출력 양식:",
        "`![](https://two-life.org/DAWN/[캐릭터코드]/[상황코드].webp)`", "\"대사\"", "레제:REZE", "이미지",
        "01 기본", "02 미소", "03 신남", "04 들뜸", "05 슬픔", "06 눈물글썽거림", "추천 부탁드려요!")
    ImageCodes.parse(t2).let { r -> check("레제", r.items.size == 6 && r.items[0].src.endsWith("/DAWN/REZE/01.webp"), "${r.items.size} ${r.items.firstOrNull()?.src} ${r.items.firstOrNull()?.label}") }

    // 3. izta: slot just "코드", "기본:0" lists, compose rule
    val t3 = sp("#상황코드 생성규칙", "최종코드=체위코드+단계코드", "※최종코드는 체위코드 뒤에 단계코드를 붙여 생성",
        "#이미지 출력양식:\"![](https://img.izta.us/L/RQZ/N/코드.webp)\"", "#일반 코드", "##감정",
        "기본:0", "희:1", "노:2", "놀람,당황:5", "##행동", "머리묶기:42", "복근:a01",
        "#체위코드", "정상위:P1", "후배위:P2", "#단계코드", "시작:s1", "절정:s2")
    ImageCodes.parse(t3).let { r ->
        val srcs = r.items.map { it.src.substringAfterLast('/') }
        check("izta", "0.webp" in srcs && "5.webp" in srcs && "a01.webp" in srcs && "P1s1.webp" in srcs && "P2s2.webp" in srcs && "P1.webp" !in srcs,
            "${r.items.size} ${srcs.take(12)}")
    }

    // 4. NY: slot in single quotes, list under "###상황코드목록" with a "상황코드(일반코드)" sub-heading
    val t4 = sp("##최상위 규칙", "**URL 형식:** :'![](https://pub-bfb7.r2.dev/NY/'상황코드'.webp)'", "##**코드 선택**",
        "-상황에가장적합한`상황코드`를아래목록에서선택하여URL을완성", "###상황코드목록", "상황코드(일반코드)",
        "01=기본", "02=기쁨", "03=슬픔")
    ImageCodes.parse(t4).let { r -> check("NY", r.items.size == 3 && r.items[0].src == "https://pub-bfb7.r2.dev/NY/01.webp", "${r.items.size} ${r.items.map { it.src }} ${r.items.firstOrNull()?.label}") }

    // 5. A list of image links, each labelled
    val t5 = listOf("출력 형식", "웃음: https://i.imgur.com/a.png", "![슬픔](https://i.imgur.com/b.png)", "<img src=\"https://i.imgur.com/c.png\"> 화남").joinToString("\n")
    ImageCodes.parse(t5).let { r -> check("링크 목록", r.items.map { it.label } == listOf("웃음", "슬픔", "화남") && r.items[2].src == "https://i.imgur.com/c.png", "${r.items.map { it.label + "=" + it.src }}") }

    // 6. {slot} with a comma list
    val t6 = sp("출력: <img src=\"https://x.r2.dev/char/{감정}.png\">", "감정: 웃음, 슬픔, 화남")
    ImageCodes.parse(t6).let { r -> check("중괄호", r.items.size == 3 && r.items[0].src.endsWith("/char/" + Pct.encode("웃음") + ".png"), "${r.items.map { it.src }}") }

    // 7. Path piece that is a list name (no 코드 word, no brackets)
    val t7 = sp("표정: smile, sad, angry", "출력 양식: ![](https://cdn.example.com/kai/표정.webp)")
    ImageCodes.parse(t7).let { r -> check("경로=목록이름", r.items.size == 3 && r.items[0].src.endsWith("/kai/smile.webp"), "${r.items.map { it.src }}") }

    // PromptTrim keeps the lists that come after the link
    val trimmed = PromptTrim.trim("안녕하세요 공유합니다\n\n" + t2, "", "")
    check("자르기-레제", trimmed.contains("06 눈물글썽거림") && trimmed.contains("레제:REZE") && !trimmed.contains("추천 부탁"), trimmed.takeLast(60).replace("\n", "⏎"))
    val trimmed4 = PromptTrim.trim(sp("이름: 나유타", "성격: 밝음") + "\n\n" + t4 + "\n\n즐겁게 써주세요 감사합니다 다음에도 좋은 캐릭터 들고 올게요 많관부", "", "")
    check("자르기-NY", trimmed4.contains("03=슬픔") && trimmed4.startsWith("이름: 나유타") && !trimmed4.contains("감사합니다"), trimmed4.takeLast(40).replace("\n", "⏎"))

    // cleanUrl
    check("cleanUrl", ImageCodes.cleanUrl("https://a.com/x.png)\"대사\"") == "https://a.com/x.png" && ImageCodes.cleanUrl("https://a.com/x.png\">") == "https://a.com/x.png"
        && ImageCodes.cleanUrl("https://a.com/NY/'상황코드'.webp)'") == "https://a.com/NY/'상황코드'.webp", "ok?")

    println(if (fails == 0) "ALL PASS" else "$fails FAILED")
}
