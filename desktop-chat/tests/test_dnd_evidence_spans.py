import copy
import json

import pytest

from vox_chat.common import ChatError, digest
from vox_chat.grounding import (_source_spans, freeze_review, review_generation_options,
                                review_messages, validate_review, _quantities)
from test_dnd_grounded_review import (BOOK, WEB, context, prepared, research, span_correction)


def projected(policy):
    return json.loads(review_messages(policy, 'Compare balancing opinions',
        'Provisional claim [L5] and (W1); these labels are not evidence.', '5e-2014', 48000)[1]['content'])


def test_new_span_policy_keeps_exact_qualifications_but_exposes_no_old_source_aliases():
    _,policy,sources=prepared(2)
    payload=projected(policy)
    assert policy['version']==2 and payload['unavailable_source_count']==1
    assert 'L5' not in json.dumps(payload) and 'W1' not in json.dumps(payload)
    assert all('source_id' not in unit and 'id' not in unit for unit in payload['evidence'])
    answer,ledger=validate_review(json.dumps(span_correction(payload['evidence'])),policy,sources,'Compare balancing opinions')
    assert '[L5]' in answer and '[W1]' in answer and ledger['version']==2
    assert ledger['claims'][0]['supports'][0]['quote']==BOOK
    assert ledger['claims'][0]['supports'][0]['id']=='L5'
    assert ledger['claims'][1]['supports'][0]['quote']==WEB
    assert 'if the item has that ability' in ledger['claims'][0]['supports'][0]['quote']


@pytest.mark.parametrize('defect',['invented_span','duplicate_span','quote_field','source_alias_field','marker_in_text','span_in_text','number'])
def test_span_output_cannot_supply_repaired_quotes_or_invented_support(defect):
    _,policy,sources=prepared(2);value=span_correction(projected(policy)['evidence'])
    first=value['claims'][0]
    if defect=='invented_span':first['supports'][0]['span_id']='E'+'0'*24
    if defect=='duplicate_span':first['supports'].append(copy.deepcopy(first['supports'][0]))
    if defect=='quote_field':first['supports'][0]['quote']='A proposed repaired quote must never become evidence.'
    if defect=='source_alias_field':first['supports'][0]['id']='L5'
    if defect=='marker_in_text':first['text']+=' (L5)'
    if defect=='span_in_text':first['text']+=' '+first['supports'][0]['span_id']
    if defect=='number':first['text']='This always increases challenge rating by 17.'
    with pytest.raises(ChatError,match='grounding_review_invalid'):
        validate_review(json.dumps(value),policy,sources,'Compare balancing opinions')


@pytest.mark.parametrize('defect',['unit_text','range','span_hash','span_id','edition','source_id'])
def test_frozen_spans_are_bound_to_original_source_edition_ranges_and_hashes(defect):
    _,policy,sources=prepared(2);value=span_correction(projected(policy)['evidence'])
    unit=next(unit for unit in policy['units'] if unit['id']=='L5')
    if defect=='unit_text':unit['text']=unit['text'].replace('can remove','must remove')
    if defect=='range':unit['spans'][0]['start']+=1
    if defect=='span_hash':unit['spans'][0]['text_sha256']='0'*64
    if defect=='span_id':unit['spans'][0]['span_id']='E'+'0'*24
    if defect=='edition':next(source for source in sources if source['id']=='L5')['edition']='3.5e'
    if defect=='source_id':next(source for source in sources if source['id']=='L5')['source_id']='f'*64
    with pytest.raises(ChatError,match='grounding_policy_invalid|grounding_review_invalid'):
        validate_review(json.dumps(value),policy,sources,'Compare balancing opinions')


def test_two_distinct_spans_from_one_source_are_retained_and_only_citation_is_deduplicated():
    ctx=context();ctx['research']=research()
    first='The item can lose a resistance while the character remains below the required level.'
    second='When the character gains levels, later progression applies only if the item has that ability.'
    ctx['primary'][1]['text']=first+'\n\n'+second
    policy=freeze_review(ctx);unit=next(unit for unit in policy['units'] if unit['id']=='L5')
    value={'version':2,'claims':[{'text':'Removing a resistance is an option; later progression remains conditional on the item having that ability.',
        'supports':[{'span_id':span['span_id']} for span in unit['spans']]}],'advice':[]}
    answer,ledger=validate_review(json.dumps(value),policy,[*ctx['sources'],*ctx['research']['sources']],'Explain the optional progression')
    assert len(unit['spans'])==2 and answer.count('[L5]')==1
    assert [support['quote'] for support in ledger['claims'][0]['supports']]==[first,second]
    assert [support['id'] for support in ledger['claims'][0]['supports']]==['L5','L5']


@pytest.mark.parametrize('claim',['Encounter difficulty changes by 2%.','This increases CR by 2.','The item deals 2 damage.'])
def test_present_number_cannot_be_reused_as_a_different_quantity_unit(claim):
    ctx=context()
    ctx['primary'][1]['text']='A tier 2 item belongs to a rarity category with its own special description and assumptions.'
    policy=freeze_review(ctx);unit=next(unit for unit in policy['units'] if unit['id']=='L5')
    value={'version':2,'claims':[{'text':claim,'supports':[{'span_id':unit['spans'][0]['span_id']}]}],'advice':[]}
    with pytest.raises(ChatError,match='grounding_review_invalid'):
        validate_review(json.dumps(value),policy,ctx['sources'],'Explain balancing opinions')


def test_percentage_is_allowed_only_with_matching_explicit_source_value_and_unit():
    ctx=context()
    ctx['primary'][1]['text']='Two percent of the examples in this discussion used the optional rule under the stated assumptions.'
    policy=freeze_review(ctx);unit=next(unit for unit in policy['units'] if unit['id']=='L5')
    value={'version':2,'claims':[{'text':'The discussion reports that 2% of its examples used the optional rule.',
        'supports':[{'span_id':unit['spans'][0]['span_id']}]}],'advice':[]}
    answer,_=validate_review(json.dumps(value),policy,ctx['sources'],'Describe this discussion')
    assert '2%' in answer


def test_shared_unit_range_keeps_both_endpoints_when_the_paraphrase_moves_the_label():
    assert _quantities('This applies at levels 1-4.')==_quantities('This applies at 1–4 levels.')=={('1','level'),('4','level')}


@pytest.mark.parametrize('fraction',['1/2','1/4','1/8'])
def test_fractional_cr_stays_atomic_in_both_orientations_and_cannot_become_whole_numbers(fraction):
    assert _quantities('CR '+fraction)==_quantities(fraction+' CR')=={(fraction,'cr')}
    ctx=context()
    ctx['primary'][1]['text']='This creature has CR '+fraction+' under the stated encounter assumptions for this example.'
    policy=freeze_review(ctx);unit=next(unit for unit in policy['units'] if unit['id']=='L5')
    value={'version':2,'claims':[{'text':'The example creature has '+fraction+' CR.',
        'supports':[{'span_id':unit['spans'][0]['span_id']}]}],'advice':[]}
    assert fraction in validate_review(json.dumps(value),policy,ctx['sources'],'Describe this creature')[0]
    for whole in fraction.split('/'):
        value['claims'][0]['text']='The example creature has CR '+whole+'.'
        with pytest.raises(ChatError,match='grounding_review_invalid'):
            validate_review(json.dumps(value),policy,ctx['sources'],'Describe this creature')


@pytest.mark.parametrize('text',[
    "Optional variant.\n\nA character can exchange an item after the required rest and the referee's approval.",
    "A character can exchange an item after the required rest and the referee's approval.\n\nFor the whole party.",
    "A character can exchange an item after the required rest and the referee's approval.\n\nOptional variant.\n\nThe character must have the required ability and meet the stated progression conditions before using it."])
def test_short_headings_and_qualifications_remain_exact_selectable_neighboring_context(text):
    unit={'id':'L5','source_id':'a'*64,'text':text,'text_sha256':digest(text.encode())}
    quotes=[text[span['start']:span['end']] for span in _source_spans(unit)]
    short='Optional variant.' if 'Optional variant.' in text else 'For the whole party.'
    assert quotes and all(short in quote for quote in quotes)
    assert all(quote in text and len(quote.split())>=8 for quote in quotes)


def test_long_paragraph_windows_preserve_original_sentences_and_ranges_without_repair():
    text=' '.join(f'Sentence {number}: the character may use this optional ability only while holding the marked item and meeting its stated conditions.'
                  for number in range(20))
    unit={'id':'L5','source_id':'a'*64,'text':text,'text_sha256':digest(text.encode())}
    spans=_source_spans(unit)
    assert len(spans)>1
    for span in spans:
        quote=text[span['start']:span['end']]
        assert len(quote)<=1200 and quote.startswith('Sentence ') and quote.endswith('.')
        assert digest(quote.encode())==span['text_sha256']
    assert any(right['start']<left['end'] for left,right in zip(spans,spans[1:]))
    oversized='One unbroken sentence '+'word '*400+'.'
    assert _source_spans({**unit,'text':oversized,'text_sha256':digest(oversized.encode())})==[]


def test_long_markdown_table_windows_preserve_whole_rows_without_fabricated_headers():
    text='| Rarity | Party assumptions | Quantity |\n| --- | --- | --- |\n'+''.join(
        '| rare | This example applies to the entire party under the stated encounter assumptions | 2 |\n' for _ in range(25))
    unit={'id':'L5','source_id':'a'*64,'text':text,'text_sha256':digest(text.encode())}
    spans=_source_spans(unit)
    assert len(spans)>1
    assert any('Party assumptions' in text[span['start']:span['end']] for span in spans)
    for span in spans:
        quote=text[span['start']:span['end']]
        assert quote.startswith('|') and quote.endswith('|') and len(quote)<=1200


def test_v2_never_downgrades_when_frozen_format_is_removed():
    _,policy,_=prepared(2)
    policy.pop('response_format');policy.pop('response_format_sha256')
    with pytest.raises(ChatError,match='grounding_policy_invalid'):review_generation_options(policy)


def test_observed_level_ocr_unit_keeps_exact_quote_and_rejects_other_levels():
    ctx=context()
    text='Beginning at 18th leveI, you can cast many of your druid spells in beast shape.'
    ctx['primary'][1]['text']=text
    policy=freeze_review(ctx);unit=next(u for u in policy['units'] if u['id']=='L5')
    value={'version':2,'claims':[{'text':'The feature applies at 18th level.',
           'supports':[{'span_id':unit['spans'][0]['span_id']}]}],'advice':[]}
    answer,ledger=validate_review(json.dumps(value),policy,ctx['sources'],'What level?')
    assert '18th level' in answer and ledger['claims'][0]['supports'][0]['quote']==text
    value['claims'][0]['text']='The feature applies at 8th level.'
    with pytest.raises(ChatError):validate_review(json.dumps(value),policy,ctx['sources'],'What level?')
