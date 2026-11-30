# RAG evaluation

Run: 2026-11-30 07:23 EST  
Model runtime: Ollama 0.40.18  
Vector store: Qdrant (one collection per variant)  
Re-rendered: 2026-11-30 from `rag-eval-20261130-0723.json` with the current metrics  
Corpus: 14 documents (`knowledge-base/documents.json`)  
Questions: 34 (`eval/questions.json`): 30 answerable (21 English, 9 Spanish) and 4 that the corpus cannot answer  
Top-k: 4

## Retrieval

Metrics over the answerable questions. *Misses* are answerable questions whose relevant document is not in the top 4; they are left out of the mean relevant score and count as wrong at every threshold. *Best threshold* is the similarity cut-off that best separates answerable questions (relevant document retrieved and above it) from unanswerable ones (nothing above it); *accuracy* is the share of all questions classified correctly at that cut-off.

| Variant | Prefixes | Hit@1 | Hit@4 | Recall@4 | MRR | Hit@1 EN | Hit@1 ES | Misses | Mean score relevant / unanswerable | Best threshold (accuracy) | Query p50 | Indexing |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| nomic-embed-text (no prefix, v0.2.0 default) | no | 0.87 | 0.97 | 0.95 | 0.91 | 1.00 | 0.56 | 1 | 0.69 / 0.50 | 0.42 (85%) | 17 ms | 247 ms |
| nomic-embed-text | yes | 0.83 | 0.97 | 0.95 | 0.89 | 1.00 | 0.44 | 1 | 0.71 / 0.55 | 0.44 (85%) | 21 ms | 229 ms |
| nomic-embed-text-v2-moe | yes | 1.00 | 1.00 | 0.98 | 1.00 | 1.00 | 1.00 | 0 | 0.59 / 0.25 | 0.38 (97%) | 33 ms | 249 ms |
| qwen3-embedding:0.6b (v0.3.0 default) | yes | 1.00 | 1.00 | 0.98 | 1.00 | 1.00 | 1.00 | 0 | 0.71 / 0.40 | 0.55 (100%) | 40 ms | 491 ms |
| embeddinggemma | yes | 1.00 | 1.00 | 0.98 | 1.00 | 1.00 | 1.00 | 0 | 0.57 / 0.26 | 0.40 (97%) | 29 ms | 300 ms |

### Misses (relevant document not ranked first)

| Variant | Question | Expected | Ranked |
|---|---|---|---|
| nomic-embed-text (no prefix, v0.2.0 default) | q22 ¿Cuántos días tengo para pedir un reembolso completo? | doc:refund-policy | doc:brewing-guide, doc:refund-policy, doc:qdrant, doc:coffee-origins |
| nomic-embed-text (no prefix, v0.2.0 default) | q23 ¿Cuánto cuesta el envío exprés? | doc:shipping-policy | doc:coffee-origins, doc:loyalty-program, doc:order-statuses, doc:refund-policy |
| nomic-embed-text (no prefix, v0.2.0 default) | q27 ¿Cuándo caducan los puntos del programa de fidelidad? | doc:loyalty-program | doc:coffee-origins, doc:loyalty-program, doc:campaign-approval, doc:refund-policy |
| nomic-embed-text (no prefix, v0.2.0 default) | q28 ¿En qué horario atiende el equipo de soporte? | doc:support-hours | doc:brewing-guide, doc:qdrant, doc:support-hours, doc:loyalty-program |
| nomic-embed-text | q22 ¿Cuántos días tengo para pedir un reembolso completo? | doc:refund-policy | doc:brewing-guide, doc:refund-policy, doc:coffee-origins, doc:qdrant |
| nomic-embed-text | q23 ¿Cuánto cuesta el envío exprés? | doc:shipping-policy | doc:coffee-origins, doc:loyalty-program, doc:refund-policy, doc:sanctions-procedure |
| nomic-embed-text | q27 ¿Cuándo caducan los puntos del programa de fidelidad? | doc:loyalty-program | doc:coffee-origins, doc:loyalty-program, doc:campaign-approval, doc:refund-policy |
| nomic-embed-text | q28 ¿En qué horario atiende el equipo de soporte? | doc:support-hours | doc:brewing-guide, doc:support-hours, doc:coffee-origins, doc:loyalty-program |
| nomic-embed-text | q29 ¿Durante cuánto tiempo se guardan los datos de clientes y pedidos? | doc:data-retention | doc:sanctions-procedure, doc:support-hours, doc:data-retention, doc:loyalty-program |

## Answers

Chat model `gpt-oss:20b`, retrieval with *qwen3-embedding:0.6b (v0.3.0 default)*, similarity threshold 0.45, prompt template `answer-v1` (same as ai-service).

| Fact recall (answerable) | Abstains when it should (unanswerable) | Abstains when it should not (answerable) | Answer latency p50 |
|---|---|---|---|
| 0.98 | 100% | 0% | 2079 ms |

Fact recall checks that the expected facts (numbers, names) appear in the answer; abstention is detected with a phrase heuristic. Both are approximations of answer quality, not a substitute for human review.

| Question | Sources | Fact recall | Abstained | Answer |
|---|---|---|---|---|
| q01 How many days do customers have to request a full refund? | doc:refund-policy, doc:data-retention | 1.00 | no | Customers have 30 days from the delivery date to request a full refund. |
| q02 How long does it take to process a refund? | doc:refund-policy | 1.00 | no | Refunds are processed in **5 business days**. |
| q03 How much does express shipping cost? | doc:shipping-policy, doc:subscription-plans, doc:order-statuses | 1.00 | no | Express shipping costs $15. |
| q04 From what order amount is shipping free? | doc:shipping-policy, doc:order-statuses | 1.00 | no | Shipping is free for orders that exceed $50. |
| q05 Can I cancel an order that has already shipped? | doc:order-statuses, doc:refund-policy, doc:shipping-policy | 1.00 | no | No, you can only cancel an order while it is still in the **PENDING** status. Once it has shipped, cancellation is no longer possible. |
| q06 What does the order status SHIPPED mean? | doc:order-statuses, doc:shipping-policy | 1.00 | no | SHIPPED means the parcel has left the warehouse and a tracking number has been assigned. |
| q07 What must happen when a new business customer matches the sanctions list? | doc:sanctions-procedure, doc:wholesale-accounts, doc:campaign-approval | 1.00 | no | When a new business customer matches the sanctions list, the transaction must be **blocked immediately** and the **compliance team must be notified within 24 ho… |
| q08 Who reviews possible false positives in sanctions screening? | doc:sanctions-procedure | 1.00 | no | Possible false positives are reviewed by the compliance officer, never by the sales team. |
| q09 Who has to approve a marketing campaign of 25,000 dollars? | doc:campaign-approval | 1.00 | no | A marketing campaign with a budget of $25,000 must be approved by the CFO. |
| q10 Which channels can marketing campaigns run on? | doc:campaign-approval | 1.00 | no | The marketing team can run campaigns on **LinkedIn, Facebook, and Google Ads**. |
| q11 How much does the Pro subscription cost per month? | doc:subscription-plans, doc:campaign-approval | 1.00 | no | The Pro subscription costs **$35 per month**. |
| q12 For how long can I pause my coffee subscription? | doc:subscription-plans, doc:refund-policy, doc:wholesale-accounts | 1.00 | no | You can pause your coffee subscription for up to **3 months**. |
| q13 How many loyalty points do I need for a voucher? | doc:loyalty-program | 1.00 | no | You need 100 loyalty points to redeem a voucher. |
| q14 What is the minimum order for a wholesale account? | doc:wholesale-accounts | 1.00 | no | The minimum order for a wholesale account is **20 kg of coffee**. |
| q15 What does a cafe need to open a wholesale account? | doc:wholesale-accounts | 1.00 | no | To open a wholesale account, a café must: 1. **Provide a valid tax ID** for the business. 2. **Pass a sanctions screening** of the business. 3. **Place a minimu… |
| q16 On which days is customer support available? | doc:support-hours | 1.00 | no | Customer support is available Monday through Friday. |
| q17 How long are chat transcripts with the assistant kept? | doc:data-retention, doc:support-hours | 1.00 | no | Chat transcripts with the assistant are kept for **90 days**. |
| q18 What water temperature should I use for pour-over coffee? | doc:brewing-guide | 1.00 | no | For pour‑over coffee, use water between **92 °C and 96 °C**. |
| q19 Is there a risk of nut allergens in your coffee? | doc:allergens, doc:coffee-origins | 1.00 | no | Yes. While the coffee beans themselves are free of dairy and gluten, the roasting facility also processes hazelnut flavoring for the flavored range. This means … |
| q20 Which region do your Ethiopian beans come from? | doc:coffee-origins | 1.00 | no | Ethiopian beans come from the Yirgacheffe region. |
| q21 Which vector database does the assistant use for retrieval? | doc:qdrant | 1.00 | no | The assistant uses **Qdrant** as its vector database for retrieval. |
| q22 ¿Cuántos días tengo para pedir un reembolso completo? | doc:refund-policy | 1.00 | no | Tienes 30 días desde la entrega para solicitar un reembolso completo. |
| q23 ¿Cuánto cuesta el envío exprés? | doc:shipping-policy | 1.00 | no | El envío exprés cuesta 15 dólares. |
| q24 ¿Puedo cancelar un pedido que ya fue enviado? | doc:order-statuses, doc:refund-policy | 1.00 | no | No, no puedes cancelar un pedido que ya ha sido enviado. Según la política de estados de pedido, un pedido solo puede cancelarse mientras esté en estado **PENDI… |
| q25 ¿Quién tiene que aprobar una campaña de marketing de 20.000 dólares? | doc:campaign-approval | 1.00 | no | El CFO debe aprobar una campaña de marketing de 20.000 dólares. |
| q26 ¿Cuánto cuesta al mes el plan Basic de suscripción? | doc:subscription-plans, doc:campaign-approval | 1.00 | no | El plan Basic de suscripción cuesta 19 dólares al mes. |
| q27 ¿Cuándo caducan los puntos del programa de fidelidad? | doc:loyalty-program | 1.00 | no | Los puntos del programa de fidelidad caducan 12 meses después de que se ganen. |
| q28 ¿En qué horario atiende el equipo de soporte? | doc:support-hours | 0.50 | no | El equipo de soporte atiende de lunes a viernes, de 8:00 am a 6:00 pm (hora del Pacífico). Durante ese horario también está disponible la línea telefónica para … |
| q29 ¿Durante cuánto tiempo se guardan los datos de clientes y pedidos? | doc:data-retention, doc:refund-policy | 1.00 | no | Los datos de clientes y pedidos se conservan durante **5 años** para cumplir con las obligaciones fiscales. |
| q30 ¿De qué región de Colombia son los granos de café? | doc:coffee-origins, doc:allergens | 1.00 | no | Los granos de café de Colombia provienen de la región de **Huila**. |
| q31 Who is the CEO of the company? |  | n/a | yes | I’m sorry, but I don’t have that information. |
| q32 How much do your espresso machines cost? | doc:brewing-guide | n/a | yes | I’m sorry, but I don’t have that information. |
| q33 ¿Cuál es la contraseña del wifi de la oficina? |  | n/a | yes | Lo siento, pero no puedo ayudar con eso. |
| q34 ¿Tienen una tienda física en Madrid? |  | n/a | yes | Lo siento, no dispongo de esa información. |
