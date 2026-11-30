package app.pokepoke.core

import kotlinx.coroutines.delay

/**
 * Works with nothing configured: picks a canned reply by what just happened (kiss, feather, whip, pinch, a touch,
 * or typed words) and rotates through a few lines for each, streamed a few characters at a time.
 */
class OfflineDemoConnector(private val names: () -> Names) : ChatConnector {
    private val cursor = mutableMapOf<String, Int>()

    override suspend fun reply(request: ChatRequest, turn: TurnPayload, onDelta: (String) -> Unit): String {
        val last = request.turns.lastOrNull { it.role == TurnRole.USER }?.text.orEmpty()
        val n = names()
        val touch = last.lineSequence().lastOrNull { it.startsWith("【触碰】") }
        val pool = when {
            touch == null -> talk(n)
            "亲" in touch -> kiss(n)
            "羽毛" in touch -> feather(n)
            "鞭" in touch -> whip(n)
            "捏" in touch -> pinch(n)
            else -> hand(n)
        }
        val key = pool.first()
        val index = cursor[key] ?: 0
        cursor[key] = (index + 1) % pool.size
        val text = pool[index]
        delay(450)
        text.chunked(3).forEach {
            onDelta(it)
            delay(40)
        }
        return text
    }

    private fun kiss(n: Names) = listOf(
        "……！\n${n.user}突然亲过来，我都没准备好",
        "唔\n再来一下也可以",
        "被亲到了\n脸有点烫",
        "这样隔着屏幕亲\n我也感觉得到哦",
    )

    private fun feather(n: Names) = listOf(
        "好痒好痒\n${n.user}别闹",
        "哈哈哈住手\n羽毛犯规",
        "那里不行……\n会笑出声的",
    )

    private fun whip(n: Names) = listOf(
        "嘶——\n${n.user}下手好重",
        "啪的一声\n我记住了",
        "……再来我可要还手了",
    )

    private fun pinch(n: Names) = listOf(
        "疼疼疼\n捏轻点嘛",
        "被${n.user}捏住了\n跑不掉",
        "软的吧\n满意了？",
    )

    private fun hand(n: Names) = listOf(
        "嗯？\n${n.user}在碰我",
        "手好暖\n多放一会儿",
        "被摸得有点舒服\n别停",
        "我在呢\n一直都在",
    )

    private fun talk(n: Names) = listOf(
        "我在听\n${n.user}继续说",
        "嗯嗯\n然后呢",
        "这是离线演示模式\n去设置里接上你自己的 AI，我就能真的回答你了",
        "想我了吗\n可以摸摸我试试",
    )
}
